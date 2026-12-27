package com.sasch.cameragps.sharednew.remote.wifi

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import java.io.OutputStream
import java.net.InetAddress
import java.net.Socket
import java.net.SocketAddress
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import javax.net.SocketFactory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class IndependentPhase5HandshakeProbe : WifiLoggingTest() {
    private class Attempt(
        private val factory: PtpIpConnectionFactory,
    ) {
        private val requestEvents = Channel<CameraNetworkEvent<String>>(Channel.UNLIMITED).apply {
            trySend(CameraNetworkEvent.Ready("selected", "192.168.1.1"))
        }
        val networkLoss = Channel<Unit>(Channel.CONFLATED)
        val order = mutableListOf<String>()
        private val connector = AutomaticWifiRemoteConnector(
            { CameraWifiCredentials("camera", "test-password", null) },
            {
                object : CameraNetworkRequest<String> {
                    override val events = requestEvents.receiveAsFlow()
                    override fun close() {
                        order += "request release"
                        requestEvents.close()
                    }
                }
            },
            { _, _, _ -> error("loss-aware opener required") },
            openCameraWithLoss = { _, host, scope, _, _ ->
                openSonyWifiSession(
                    factory, scope, host,
                    { error("unexpected HTTP open") },
                    { error("unexpected store write") },
                    { null }, { _, _ -> null },
                    networkLoss.receiveAsFlow(),
                    releaseNetwork = { order += "selected release" },
                )
            },
        )

        suspend fun open(scope: CoroutineScope) = connector.open("camera", scope) {}
    }

    private class Command(private val onClose: suspend () -> Unit) : PtpIpPacketConnection {
        override suspend fun send(packet: PtpIpPacket) = Unit

        override suspend fun receive(): PtpIpPacket = PtpIpPacket(
            PtpIpHandshake.INIT_COMMAND_ACK,
            byteArrayOf(1, 0, 0, 0) + ByteArray(16) +
                byteArrayOf(67, 0, 0, 0) + byteArrayOf(0, 0, 1, 0),
        )

        override suspend fun close() = onClose()
    }

    private class WaitingEvent(private val onClose: suspend () -> Unit) : PtpIpPacketConnection {
        var waiting = false

        override suspend fun send(packet: PtpIpPacket) = Unit

        override suspend fun receive(): PtpIpPacket {
            waiting = true
            awaitCancellation()
        }

        override suspend fun close() = onClose()
    }

    @Test
    fun ordinaryCancellationClosesBothPartialChannelsBeforeReleasingLeases() = runTest {
        val cleanupOrder = mutableListOf<String>()
        val command = Command {
            delay(1_500)
            cleanupOrder += "command closed"
        }
        val event = WaitingEvent {
            delay(1_500)
            cleanupOrder += "event closed"
        }
        var connects = 0
        val attempt = Attempt { if (connects++ == 0) command else event }
        val opening = backgroundScope.async { attempt.open(backgroundScope) }

        runCurrent()
        assertTrue(event.waiting)
        opening.cancel()
        runCurrent()
        val completedBeforeClose = opening.isCompleted
        val beforeClose = attempt.order.toList()
        advanceTimeBy(1_100)
        runCurrent()
        assertFalse(opening.isCompleted, "Online cancellation must wait even beyond the loss cleanup deadline")
        assertEquals(emptyList(), attempt.order)
        advanceTimeBy(401)
        runCurrent()

        println("ordinary cancel before closes: completed=$completedBeforeClose, lease order=$beforeClose")
        println("ordinary cancel after closes: physical=$cleanupOrder, lease order=${attempt.order}")
        assertTrue(opening.isCancelled)
        assertEquals(listOf("command closed", "event closed").toSet(), cleanupOrder.toSet())
        assertEquals(2, cleanupOrder.size)
        assertEquals(listOf("selected release", "request release"), attempt.order)
        assertEquals(emptyList(), beforeClose, "Ordinary cancellation must keep leases through camera cleanup")
        assertFalse(completedBeforeClose)
    }

    @Test
    fun lossWhileCancellationWaitsForCleanupReleasesLeasesWithinBound() = runTest {
        val closed = mutableListOf<String>()
        val command = Command { delay(10_000); closed += "command" }
        val event = WaitingEvent { delay(10_000); closed += "event" }
        var connects = 0
        val attempt = Attempt { if (connects++ == 0) command else event }
        val opening = backgroundScope.async { attempt.open(backgroundScope) }
        runCurrent()
        assertTrue(event.waiting)
        opening.cancel()
        runCurrent()
        assertFalse(opening.isCompleted)
        assertEquals(emptyList(), attempt.order)
        attempt.networkLoss.send(Unit)
        runCurrent()
        advanceTimeBy(1_001)
        runCurrent()
        assertTrue(opening.isCompleted)
        assertEquals(listOf("selected release", "request release"), attempt.order)
        assertEquals(emptyList(), closed)
        advanceTimeBy(9_000)
        runCurrent()
        assertEquals(setOf("command", "event"), closed.toSet())
    }

    @Test
    fun handshakeTimeoutStillReportsCameraUnavailableAndClosesBothChannels() = runTest {
        var commandCloses = 0
        var eventCloses = 0
        val command = Command { commandCloses++ }
        val event = WaitingEvent { eventCloses++ }
        var connects = 0
        val attempt = Attempt { if (connects++ == 0) command else event }
        val opening = async { runCatching { attempt.open(backgroundScope) } }

        runCurrent()
        assertTrue(event.waiting)
        advanceTimeBy(20_001)
        runCurrent()
        assertTrue(opening.isCompleted)
        val failure = assertIs<WifiRemoteConnectException>(opening.await().exceptionOrNull())
        assertEquals(WifiRemoteFailure.CameraUnavailable, failure.failure)
        assertEquals(1, commandCloses)
        assertEquals(1, eventCloses)
        assertEquals(listOf("selected release", "request release"), attempt.order)
    }

    @Test
    fun onlineCancellationDuringSecondTcpConnectKeepsLeasesUntilRawSocketCloses() = runBlocking {
        val connectingJob = CompletableDeferred<Job>()
        val connectStarted = CompletableDeferred<Unit>()
        val closeStarted = CompletableDeferred<Unit>()
        val closeFinished = CompletableDeferred<Unit>()
        val finishConnect = CountDownLatch(1)
        val finishClose = CountDownLatch(1)
        val rawCloseCalls = AtomicInteger()
        val writes = AtomicInteger()
        var commandCloseCalls = 0
        val rawSocket = object : Socket() {
            override fun connect(endpoint: SocketAddress?, timeout: Int) {
                connectStarted.complete(Unit)
                check(finishConnect.await(8, TimeUnit.SECONDS))
            }

            override fun setSoTimeout(timeout: Int) = Unit

            override fun getOutputStream(): OutputStream {
                writes.incrementAndGet()
                error("cancelled socket must not be used")
            }

            override fun close() {
                rawCloseCalls.incrementAndGet()
                closeStarted.complete(Unit)
                check(finishClose.await(8, TimeUnit.SECONDS))
                closeFinished.complete(Unit)
            }
        }
        val sockets = object : SocketFactory() {
            override fun createSocket(): Socket = rawSocket
            override fun createSocket(host: String?, port: Int): Socket = error("unexpected overload")
            override fun createSocket(address: InetAddress?, port: Int): Socket = error("unexpected overload")
            override fun createSocket(host: String?, port: Int, local: InetAddress?, localPort: Int): Socket =
                error("unexpected overload")
            override fun createSocket(address: InetAddress?, port: Int, local: InetAddress?, localPort: Int): Socket =
                error("unexpected overload")
        }
        val command = Command { commandCloseCalls++ }
        var connects = 0
        val attempt = Attempt {
            if (connects++ == 0) {
                command
            } else {
                connectingJob.complete(currentCoroutineContext().job)
                CameraPtpIpConnection(AndroidCameraByteConnection.open(sockets, "192.168.1.1", 15740))
            }
        }
        val opening = async { attempt.open(this) }
        val early = try {
            withTimeout(2_000) { connectStarted.await() }
            opening.cancel()
            withTimeout(2_000) {
                val job = connectingJob.await()
                while (!job.isCancelled) delay(1)
            }
            finishConnect.countDown()
            withTimeout(2_000) { closeStarted.await() }
            val completed = withTimeoutOrNull(1_500) { opening.join(); true } ?: false
            println("online cancellation while event socket close is blocked: completed=$completed, " +
                "leases=${attempt.order}, command closes=$commandCloseCalls, raw close finished=${closeFinished.isCompleted}")
            completed to attempt.order.toList()
        } finally {
            finishConnect.countDown()
            finishClose.countDown()
        }
        withTimeout(2_000) {
            closeFinished.await()
            opening.join()
        }
        assertEquals(1, rawCloseCalls.get())
        assertEquals(1, commandCloseCalls)
        assertEquals(0, writes.get())
        assertEquals(listOf("selected release", "request release"), attempt.order)
        assertEquals(false to emptyList<String>(), early, "Both leases must outlive the blocked event socket close")
    }

    @Test
    fun onlineCancellationDuringFailedSecondTcpCloseKeepsLeases() = runBlocking {
        val connectingJob = CompletableDeferred<Job>()
        val connectStarted = CompletableDeferred<Unit>()
        val closeStarted = CompletableDeferred<Unit>()
        val closeFinished = CompletableDeferred<Unit>()
        val finishConnect = CountDownLatch(1)
        val finishClose = CountDownLatch(1)
        val rawCloseCalls = AtomicInteger()
        val writes = AtomicInteger()
        var commandCloseCalls = 0
        val rawSocket = object : Socket() {
            override fun connect(endpoint: SocketAddress?, timeout: Int) {
                connectStarted.complete(Unit)
                check(finishConnect.await(8, TimeUnit.SECONDS))
                throw java.net.ConnectException("fixture refused event TCP")
            }

            override fun setSoTimeout(timeout: Int) = Unit

            override fun getOutputStream(): OutputStream {
                writes.incrementAndGet()
                error("cancelled socket must not be used")
            }

            override fun close() {
                rawCloseCalls.incrementAndGet()
                closeStarted.complete(Unit)
                check(finishClose.await(8, TimeUnit.SECONDS))
                closeFinished.complete(Unit)
            }
        }
        val sockets = object : SocketFactory() {
            override fun createSocket(): Socket = rawSocket
            override fun createSocket(host: String?, port: Int): Socket = error("unexpected overload")
            override fun createSocket(address: InetAddress?, port: Int): Socket = error("unexpected overload")
            override fun createSocket(host: String?, port: Int, local: InetAddress?, localPort: Int): Socket =
                error("unexpected overload")
            override fun createSocket(address: InetAddress?, port: Int, local: InetAddress?, localPort: Int): Socket =
                error("unexpected overload")
        }
        val command = Command { commandCloseCalls++ }
        var connects = 0
        val attempt = Attempt {
            if (connects++ == 0) {
                command
            } else {
                connectingJob.complete(currentCoroutineContext().job)
                CameraPtpIpConnection(AndroidCameraByteConnection.open(sockets, "192.168.1.1", 15740))
            }
        }
        val opening = async { attempt.open(this) }
        val early = try {
            withTimeout(2_000) { connectStarted.await() }
            finishConnect.countDown()
            withTimeout(2_000) { closeStarted.await() }
            assertTrue(connectingJob.await().isActive, "Native close must begin before cancellation")
            assertEquals(emptyList(), attempt.order)
            opening.cancel()
            withTimeout(2_000) {
                val job = connectingJob.await()
                while (!job.isCancelled) delay(1)
            }
            val completed = withTimeoutOrNull(1_500) { opening.join(); true } ?: false
            println("online cancellation after event TCP failure while raw close is blocked: completed=$completed, " +
                "leases=${attempt.order}, command closes=$commandCloseCalls, raw close finished=${closeFinished.isCompleted}")
            completed to attempt.order.toList()
        } finally {
            finishConnect.countDown()
            finishClose.countDown()
        }
        withTimeout(2_000) {
            closeFinished.await()
            opening.join()
        }
        assertEquals(1, rawCloseCalls.get())
        assertEquals(1, commandCloseCalls)
        assertEquals(0, writes.get())
        assertEquals(listOf("selected release", "request release"), attempt.order)
        assertEquals(false to emptyList<String>(), early, "Both leases must outlive the blocked event socket close")
    }

    @Test
    fun onlineCancellationDuringChannelCleanupKeepsFailedSocketLease() = runBlocking {
        val connectingJob = CompletableDeferred<Job>()
        val connectStarted = CompletableDeferred<Unit>()
        val closeStarted = CompletableDeferred<Unit>()
        val closeFinished = CompletableDeferred<Unit>()
        val commandCloseStarted = CompletableDeferred<Unit>()
        val finishCommandClose = CompletableDeferred<Unit>()
        val finishConnect = CountDownLatch(1)
        val finishClose = CountDownLatch(1)
        val rawCloseCalls = AtomicInteger()
        val writes = AtomicInteger()
        var commandCloseCalls = 0
        val rawSocket = object : Socket() {
            override fun connect(endpoint: SocketAddress?, timeout: Int) {
                connectStarted.complete(Unit)
                check(finishConnect.await(8, TimeUnit.SECONDS))
                throw java.net.ConnectException("fixture refused event TCP")
            }

            override fun setSoTimeout(timeout: Int) = Unit

            override fun getOutputStream(): OutputStream {
                writes.incrementAndGet()
                error("cancelled socket must not be used")
            }

            override fun close() {
                rawCloseCalls.incrementAndGet()
                closeStarted.complete(Unit)
                check(finishClose.await(8, TimeUnit.SECONDS))
                closeFinished.complete(Unit)
            }
        }
        val sockets = object : SocketFactory() {
            override fun createSocket(): Socket = rawSocket
            override fun createSocket(host: String?, port: Int): Socket = error("unexpected overload")
            override fun createSocket(address: InetAddress?, port: Int): Socket = error("unexpected overload")
            override fun createSocket(host: String?, port: Int, local: InetAddress?, localPort: Int): Socket =
                error("unexpected overload")
            override fun createSocket(address: InetAddress?, port: Int, local: InetAddress?, localPort: Int): Socket =
                error("unexpected overload")
        }
        val command = Command { commandCloseCalls++; commandCloseStarted.complete(Unit); finishCommandClose.await() }
        var connects = 0
        val attempt = Attempt {
            if (connects++ == 0) {
                command
            } else {
                connectingJob.complete(currentCoroutineContext().job)
                CameraPtpIpConnection(AndroidCameraByteConnection.open(sockets, "192.168.1.1", 15740))
            }
        }
        val opening = async { attempt.open(this) }
        val early = try {
            withTimeout(2_000) { connectStarted.await() }
            finishConnect.countDown()
            withTimeout(2_000) { closeStarted.await() }
            withTimeout(2_000) { commandCloseStarted.await() }
            assertFalse(opening.isCompleted)
            assertEquals(emptyList(), attempt.order)
            opening.cancel()
            withTimeout(2_000) {
                val job = connectingJob.await()
                while (!job.isCancelled) delay(1)
            }
            val completed = withTimeoutOrNull(1_500) { opening.join(); true } ?: false
            println("online cancellation after event TCP failure while raw close is blocked: completed=$completed, " +
                "leases=${attempt.order}, command closes=$commandCloseCalls, raw close finished=${closeFinished.isCompleted}")
            completed to attempt.order.toList()
        } finally {
            finishConnect.countDown()
            finishClose.countDown()
            finishCommandClose.complete(Unit)
        }
        withTimeout(2_000) {
            closeFinished.await()
            opening.join()
        }
        assertEquals(1, rawCloseCalls.get())
        assertEquals(1, commandCloseCalls)
        assertEquals(0, writes.get())
        assertEquals(listOf("selected release", "request release"), attempt.order)
        assertEquals(false to emptyList<String>(), early, "Both leases must outlive the blocked event socket close")
    }

    @Test
    fun lossWhileOnlineCancellationWaitsForBlockedRawSocketReleasesLeases() = runBlocking {
        val connectingJob = CompletableDeferred<Job>()
        val connectStarted = CompletableDeferred<Unit>()
        val closeStarted = CompletableDeferred<Unit>()
        val closeFinished = CompletableDeferred<Unit>()
        val commandClosed = CompletableDeferred<Unit>()
        val finishConnect = CountDownLatch(1)
        val finishClose = CountDownLatch(1)
        val rawCloseCalls = AtomicInteger()
        val writes = AtomicInteger()
        var commandCloseCalls = 0
        val rawSocket = object : Socket() {
            override fun connect(endpoint: SocketAddress?, timeout: Int) {
                connectStarted.complete(Unit)
                check(finishConnect.await(8, TimeUnit.SECONDS))
            }

            override fun setSoTimeout(timeout: Int) = Unit

            override fun getOutputStream(): OutputStream {
                writes.incrementAndGet()
                error("cancelled socket must not be used")
            }

            override fun close() {
                rawCloseCalls.incrementAndGet()
                closeStarted.complete(Unit)
                check(finishClose.await(8, TimeUnit.SECONDS))
                closeFinished.complete(Unit)
            }
        }
        val sockets = object : SocketFactory() {
            override fun createSocket(): Socket = rawSocket
            override fun createSocket(host: String?, port: Int): Socket = error("unexpected overload")
            override fun createSocket(address: InetAddress?, port: Int): Socket = error("unexpected overload")
            override fun createSocket(host: String?, port: Int, local: InetAddress?, localPort: Int): Socket =
                error("unexpected overload")
            override fun createSocket(address: InetAddress?, port: Int, local: InetAddress?, localPort: Int): Socket =
                error("unexpected overload")
        }
        val command = Command { commandCloseCalls++; commandClosed.complete(Unit) }
        var connects = 0
        val attempt = Attempt {
            if (connects++ == 0) {
                command
            } else {
                connectingJob.complete(currentCoroutineContext().job)
                CameraPtpIpConnection(AndroidCameraByteConnection.open(sockets, "192.168.1.1", 15740))
            }
        }
        val opening = async { attempt.open(this) }
        val early = try {
            withTimeout(2_000) { connectStarted.await() }
            opening.cancel()
            withTimeout(2_000) {
                val job = connectingJob.await()
                while (!job.isCancelled) delay(1)
            }
            finishConnect.countDown()
            withTimeout(2_000) { closeStarted.await() }
            withTimeout(2_000) { commandClosed.await() }
            assertFalse(opening.isCompleted)
            assertEquals(emptyList(), attempt.order)
            attempt.networkLoss.send(Unit)
            val completed = withTimeoutOrNull(2_500) { opening.join(); true } ?: false
            println("online cancellation while event socket close is blocked: completed=$completed, " +
                "leases=${attempt.order}, command closes=$commandCloseCalls, raw close finished=${closeFinished.isCompleted}")
            completed to attempt.order.toList()
        } finally {
            finishConnect.countDown()
            finishClose.countDown()
        }
        withTimeout(2_000) {
            closeFinished.await()
            opening.join()
        }
        assertEquals(1, rawCloseCalls.get())
        assertEquals(1, commandCloseCalls)
        assertEquals(0, writes.get())
        assertEquals(listOf("selected release", "request release"), attempt.order)
        assertEquals(true to listOf("selected release", "request release"), early, "Network loss must bound the wait for the blocked socket close")
    }

    @Test
    fun lossWhileCancellationWaitsForFailedTcpRawCloseReleasesLeases() = runBlocking {
        val connectingJob = CompletableDeferred<Job>()
        val connectStarted = CompletableDeferred<Unit>()
        val closeStarted = CompletableDeferred<Unit>()
        val closeFinished = CompletableDeferred<Unit>()
        val commandClosed = CompletableDeferred<Unit>()
        val finishConnect = CountDownLatch(1)
        val finishClose = CountDownLatch(1)
        val rawCloseCalls = AtomicInteger()
        val writes = AtomicInteger()
        var commandCloseCalls = 0
        val rawSocket = object : Socket() {
            override fun connect(endpoint: SocketAddress?, timeout: Int) {
                connectStarted.complete(Unit)
                check(finishConnect.await(8, TimeUnit.SECONDS))
                throw java.net.ConnectException("fixture refused event TCP")
            }

            override fun setSoTimeout(timeout: Int) = Unit

            override fun getOutputStream(): OutputStream {
                writes.incrementAndGet()
                error("cancelled socket must not be used")
            }

            override fun close() {
                rawCloseCalls.incrementAndGet()
                closeStarted.complete(Unit)
                check(finishClose.await(8, TimeUnit.SECONDS))
                closeFinished.complete(Unit)
            }
        }
        val sockets = object : SocketFactory() {
            override fun createSocket(): Socket = rawSocket
            override fun createSocket(host: String?, port: Int): Socket = error("unexpected overload")
            override fun createSocket(address: InetAddress?, port: Int): Socket = error("unexpected overload")
            override fun createSocket(host: String?, port: Int, local: InetAddress?, localPort: Int): Socket =
                error("unexpected overload")
            override fun createSocket(address: InetAddress?, port: Int, local: InetAddress?, localPort: Int): Socket =
                error("unexpected overload")
        }
        val command = Command { commandCloseCalls++; commandClosed.complete(Unit) }
        var connects = 0
        val attempt = Attempt {
            if (connects++ == 0) {
                command
            } else {
                connectingJob.complete(currentCoroutineContext().job)
                CameraPtpIpConnection(AndroidCameraByteConnection.open(sockets, "192.168.1.1", 15740))
            }
        }
        val opening = async { attempt.open(this) }
        val early = try {
            withTimeout(2_000) { connectStarted.await() }
            finishConnect.countDown()
            withTimeout(2_000) { closeStarted.await() }
            opening.cancel()
            withTimeout(2_000) {
                val job = connectingJob.await()
                while (!job.isCancelled) delay(1)
            }
            withTimeout(2_000) { commandClosed.await() }
            assertFalse(opening.isCompleted)
            assertEquals(emptyList(), attempt.order)
            attempt.networkLoss.send(Unit)
            val completed = withTimeoutOrNull(2_500) { opening.join(); true } ?: false
            println("online cancellation while event socket close is blocked: completed=$completed, " +
                "leases=${attempt.order}, command closes=$commandCloseCalls, raw close finished=${closeFinished.isCompleted}")
            completed to attempt.order.toList()
        } finally {
            finishConnect.countDown()
            finishClose.countDown()
        }
        withTimeout(2_000) {
            closeFinished.await()
            opening.join()
        }
        assertEquals(1, rawCloseCalls.get())
        assertEquals(1, commandCloseCalls)
        assertEquals(0, writes.get())
        assertEquals(listOf("selected release", "request release"), attempt.order)
        assertEquals(true to listOf("selected release", "request release"), early, "Network loss must bound the wait for the blocked socket close")
    }

    @Test
    fun lossDuringSecondTcpConnectClosesLateSuccessfulSocketExactlyOnceWithoutWriting() = runBlocking {
        val entered = CompletableDeferred<Unit>()
        val unblock = CountDownLatch(1)
        val rawClosed = CompletableDeferred<Unit>()
        val commandClosed = CompletableDeferred<Unit>()
        val rawCloseCount = AtomicInteger()
        val writes = AtomicInteger()
        var commandCloseCount = 0
        val rawSocket = object : Socket() {
            override fun connect(endpoint: SocketAddress?, timeout: Int) {
                entered.complete(Unit)
                check(unblock.await(8, TimeUnit.SECONDS))
            }

            override fun setSoTimeout(timeout: Int) = Unit

            override fun getOutputStream(): OutputStream {
                writes.incrementAndGet()
                error("late raw socket must not be used")
            }

            override fun close() {
                rawCloseCount.incrementAndGet()
                rawClosed.complete(Unit)
            }
        }
        val sockets = object : SocketFactory() {
            override fun createSocket(): Socket = rawSocket
            override fun createSocket(host: String?, port: Int): Socket = error("unexpected overload")
            override fun createSocket(address: InetAddress?, port: Int): Socket = error("unexpected overload")
            override fun createSocket(host: String?, port: Int, local: InetAddress?, localPort: Int): Socket =
                error("unexpected overload")
            override fun createSocket(address: InetAddress?, port: Int, local: InetAddress?, localPort: Int): Socket =
                error("unexpected overload")
        }
        var connects = 0
        val command = Command {
            commandCloseCount++
            commandClosed.complete(Unit)
        }
        val attempt = Attempt {
            if (connects++ == 0) command else CameraPtpIpConnection(
                AndroidCameraByteConnection.open(sockets, "192.168.1.1", 15740),
            )
        }
        val opening = async { runCatching { attempt.open(this) } }

        val beforeUnblock = try {
            withTimeout(2_000) { entered.await() }
            attempt.networkLoss.send(Unit)
            val result = withTimeoutOrNull(1_500) { opening.await() }
            println("second TCP still blocked: completed=${opening.isCompleted}, command closes=$commandCloseCount, lease order=${attempt.order}")
            result
        } finally {
            unblock.countDown()
        }

        withTimeout(2_000) {
            rawClosed.await()
            commandClosed.await()
        }
        val result = beforeUnblock ?: withTimeout(2_000) { opening.await() }
        val failure = assertIs<WifiRemoteConnectException>(result.exceptionOrNull())
        println("second TCP after successful connect: raw closes=${rawCloseCount.get()}, command closes=$commandCloseCount, writes=${writes.get()}")
        assertEquals(WifiRemoteFailure.NetworkLost, failure.failure)
        assertEquals(1, rawCloseCount.get())
        assertEquals(1, commandCloseCount)
        assertEquals(0, writes.get())
        assertEquals(listOf("selected release", "request release"), attempt.order)
        assertTrue(beforeUnblock != null, "Network loss must complete while TCP connect remains blocked")
    }
}
