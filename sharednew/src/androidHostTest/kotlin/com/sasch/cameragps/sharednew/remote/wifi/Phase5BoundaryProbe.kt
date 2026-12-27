package com.sasch.cameragps.sharednew.remote.wifi

import com.sasch.cameragps.sharednew.bluetooth.session.CameraSessionRegistry
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import java.net.ConnectException
import java.net.InetAddress
import java.net.Socket
import java.net.SocketAddress
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import javax.net.SocketFactory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class Phase5BoundaryProbe : WifiLoggingTest() {
    private fun number(n: Long, size: Int) = ByteArray(size) { (n ushr (it * 8)).toByte() }
    private fun string(s: String) = byteArrayOf((s.length + 1).toByte()) +
            s.flatMap { number(it.code.toLong(), 2).toList() }.toByteArray() + byteArrayOf(0, 0)

    private inner class Camera : PtpIpConnectionFactory {
        var stallCommandHandshake = false
        var version = "3.00"
        var mediaServer = "Enable"
        var vendorOpen = true
        var initialTransfer = false
        var mtpMetadata = false
        var rejectOpenSession = 0
        var blockOpenSession = 0
        var rejectExit = false
        var releaseCount = 0
        var operationDelayMs = 0L
        var previewOpened = 0
        var previewClosed = 0
        val channels = mutableListOf<Peer>()
        val operations = mutableListOf<Triple<Int, Int, List<Long>>>()
        val saved = mutableListOf<Byte>()
        var committed = false
        var eventCloseGate: CompletableDeferred<Unit>? = null
        var commandCloseGate: CompletableDeferred<Unit>? = null
        var failCommandClose = false
        var blockCloseResponse = false

        inner class Peer(val session: Int, val event: Boolean) : PtpIpPacketConnection {
            val replies = Channel<PtpIpPacket>(Channel.UNLIMITED)
            var closeCount = 0
            val closed get() = closeCount > 0
            var endOfStream = false
            private var mode: Long? = null
            override suspend fun receive(): PtpIpPacket {
                if (endOfStream) throw CameraByteStreamClosed()
                return replies.receive()
            }

            override suspend fun close() {
                closeCount++
                if (session == 1) (if (event) eventCloseGate else commandCloseGate)?.let { gate ->
                    withContext(NonCancellable) { gate.await() }
                }
                replies.close()
                if (!event && session == 1 && failCommandClose) throw IllegalStateException("after release")
            }

            override suspend fun send(packet: PtpIpPacket) {
                if (packet.type == 1) {
                    if (stallCommandHandshake) return
                    replies.send(
                        PtpIpPacket(
                            2, number(session.toLong(), 4) + ByteArray(16) +
                                    byteArrayOf(67, 0, 0, 0) + number(0x10000, 4)
                        )
                    )
                    return
                }
                if (packet.type == 3) {
                    replies.send(PtpIpPacket(4, byteArrayOf())); return
                }
                if (packet.type != 6 || endOfStream) return
                delay(operationDelayMs)
                fun read(at: Int, size: Int) = (0 until size).fold(0L) { n, i ->
                    n or ((packet.body[at + i].toLong() and 255) shl (8 * i))
                }

                val code = read(4, 2).toInt()
                val id = read(6, 4).toInt()
                val params = (10 until packet.body.size step 4).map { read(it, 4) }
                operations += Triple(session, code, params)
                if (code == 0x1003 && session == 1 && blockCloseResponse) return
                if (code == 0x9210 && session == blockOpenSession) return
                val rejected = (code == 0x9210 && session == rejectOpenSession) ||
                        (code == 0x9212 && params[1] == 0L && rejectExit)
                if (code == 0x9210 && !rejected) mode = params[1]
                val data: ByteArray? = when (code) {
                    0x1001 -> {
                        val ops =
                            listOf(0x1001, 0x1002, 0x1003, 0x9201, 0x9202, 0x9207, 0x9209, 0x923a) +
                                    (if (vendorOpen) listOf(0x9210) else emptyList()) +
                                    (if (initialTransfer || mode == 1L) listOf(
                                        0x1004, 0x1007, 0x9211, 0x9212,
                                        if (mtpMetadata) 0x9805 else 0x1008
                                    ) else emptyList())
                        val capabilities = byteArrayOf(100, 0, 6, 0, 0, 0, 1, 0, 1, 0, 0, 0, 0) +
                                number(ops.size.toLong(), 4) + ops.flatMap {
                            number(
                                it.toLong(),
                                2
                            ).toList()
                        }.toByteArray()
                        if (mode == null) {
                            capabilities + ByteArray(16) + string("Sony") + string("ILCE-7M4") + string("1.32")
                        } else capabilities
                    }

                    0x923a -> if (params.single() == 1L) {
                        "<X_ScalarWebAPI_LiveView_URL>http://192.168.1.1/live</X_ScalarWebAPI_LiveView_URL>".encodeToByteArray()
                    } else {
                        ("<Device><X_ServerVersion>$version</X_ServerVersion>" +
                                "<X_PTP_MediaServerSupport>$mediaServer</X_PTP_MediaServerSupport></Device>").encodeToByteArray()
                    }

                    0x9201 -> ByteArray(8)
                    0x9202 -> number(300, 2) + number(1, 4) + number(0xd295, 2) +
                            number(2, 4) + number(0xd2c1, 2) + number(0xd2c2, 2)

                    0x9209 -> number(1, 8) + number(0xd295, 2) + number(4, 2) +
                            byteArrayOf(0, 1) + number(0, 2) + number(1, 2) + byteArrayOf(0)

                    0x1004 -> number(1, 4) + number(1, 4)
                    0x1007 -> number(1, 4) + number(7, 4)
                    0x1008 -> number(1, 4) + number(0x3801, 2) + number(0, 2) + number(3, 4) +
                            ByteArray(40) + string("DSC0007.JPG") + byteArrayOf(0, 0, 0)

                    0x9805 -> {
                        fun prop(code: Long, kind: Long, value: ByteArray) =
                            number(7, 4) + number(code, 2) + number(kind, 2) + value
                        number(3, 4) + prop(0xdc02, 4, number(0x3801, 2)) +
                                prop(0xdc04, 8, number(3, 8)) + prop(
                            0xdc07,
                            0xffff,
                            string("DSC0007.JPG")
                        )
                    }

                    0x9211 -> byteArrayOf(1, 2, 3)
                    else -> null
                }
                if (data != null && !rejected) {
                    replies.send(PtpIpOperations.startData(id, data.size))
                    replies.send(PtpIpOperations.endData(id, data))
                }
                replies.send(
                    PtpIpPacket(
                        7,
                        number(if (rejected) 0x2019 else 0x2001, 2) + number(id.toLong(), 4)
                    )
                )
            }
        }

        override suspend fun connect(): PtpIpPacketConnection {
            if (channels.size % 2 == 0) assertTrue(
                channels.all { it.closed },
                "Old sockets must close before reconnect"
            )
            return Peer(channels.size / 2 + 1, channels.size % 2 == 1).also { channels += it }
        }

        suspend fun open(
            scope: CoroutineScope,
            browseOnly: Boolean = false,
            networkLost: Flow<Unit> = emptyFlow(),
        ): WifiRemoteConnection =
            openSonyWifiSession(
                this, scope, "192.168.1.1", {
                    previewOpened++
                    object : SonyLiveViewByteStream {
                        override suspend fun read(): ByteArray? = awaitCancellation()
                        override suspend fun close() {
                            previewClosed++
                        }
                    }
                }, {
                    object : CameraImageDestination {
                        override suspend fun write(bytes: ByteArray) {
                            saved += bytes.toList()
                        }

                        override suspend fun commit() {
                            committed = true
                        }

                        override suspend fun abort() {}
                    }
                }, { null }, { _, _ -> null }, networkLost = networkLost, releaseNetwork = { releaseCount++ }, browseOnly = browseOnly
            )

        fun openModes() = operations.filter { it.second == 0x9210 }.map { it.third }
    }



    private class Request : CameraNetworkRequest<String> {
        val channel = Channel<CameraNetworkEvent<String>>(Channel.UNLIMITED)
        override val events = channel.receiveAsFlow()
        var closes = 0
        init { channel.trySend(CameraNetworkEvent.Ready("selected", "192.168.1.1")) }
        override fun close() { closes++; channel.close() }
    }

    @Test
    fun reviewLossAlreadyQueuedBeforeOpeningKeepsNetworkLostCategory() = runTest {
        val request = Request().apply { channel.trySend(CameraNetworkEvent.Lost("selected")) }
        var opens = 0
        val automatic = AutomaticWifiRemoteConnector(
            { CameraWifiCredentials("camera", "test-password", null) },
            { request },
            { _, _, _ -> error("loss-aware opener required") },
            openCameraWithLoss = { _, _, _, _, _ ->
                opens++
                throw WifiRemoteConnectException(WifiRemoteFailure.JoinCameraWifi)
            },
        )
        val failure = assertFailsWith<WifiRemoteConnectException> {
            automatic.open("camera", backgroundScope, WifiSessionPurpose.Browse) {}
        }
        println("loss queued after Ready: opens=$opens request closes=${request.closes} failure=${failure.failure}")
        assertEquals(1, request.closes)
        assertEquals(WifiRemoteFailure.NetworkLost, failure.failure)
        assertEquals(0, opens)
    }

    @Test
    fun reviewLossBeforeCallerReceivesOpenedConnectionDoesNotPublishDeadSession() = runTest {
        val request = Request()
        val camera = Camera()
        val automatic = AutomaticWifiRemoteConnector(
            { CameraWifiCredentials("camera", "test-password", null) },
            { request },
            { _, _, _ -> error("loss-aware opener required") },
            openCameraWithLoss = { _, _, scope, _, lost ->
                camera.open(scope, networkLost = lost).also {
                    check(request.channel.trySend(CameraNetworkEvent.Lost("selected")).isSuccess)
                }
            },
        )
        val attempt = runCatching { automatic.open("camera", backgroundScope) {} }
        val opened = attempt.getOrNull()
        try {
            println("loss at open handoff: returned=${opened != null} ptpOpen=${opened?.isPtpOpen} request closes=${request.closes}")
            assertEquals(WifiRemoteFailure.NetworkLost, (attempt.exceptionOrNull() as? WifiRemoteConnectException)?.failure)
            assertEquals(1, request.closes)
        } finally { opened?.close() }
    }

    @Test
    fun reviewSelectedNetworkLossDuringSonyInitializationKeepsNetworkLostCategory() = runTest {
        val camera = Camera().apply { blockOpenSession = 1 }
        val networkLoss = Channel<Unit>(Channel.CONFLATED)
        val attempt = async { runCatching { camera.open(backgroundScope, networkLost = networkLoss.receiveAsFlow()) } }
        try {
            runCurrent()
            assertTrue(camera.operations.any { it.second == 0x9210 })
            networkLoss.send(Unit)
            runCurrent()
            assertTrue(attempt.isCompleted)
            val failure = attempt.await().exceptionOrNull() as WifiRemoteConnectException
            println("selected network lost during initialization: failure=${failure.failure} closes=${camera.channels.map { it.closeCount }} releases=${camera.releaseCount}")
            assertEquals(listOf(1, 1), camera.channels.map { it.closeCount })
            assertEquals(1, camera.releaseCount)
            assertEquals(WifiRemoteFailure.NetworkLost, failure.failure)
        } finally { attempt.cancelAndJoin() }
    }

    @Test
    fun reviewSelectedNetworkLossDuringHandshakeRetiresPromptly() = runTest {
        val camera = Camera().apply { stallCommandHandshake = true }
        val networkLoss = Channel<Unit>(Channel.CONFLATED)
        val attempt = async { runCatching { camera.open(backgroundScope, networkLost = networkLoss.receiveAsFlow()) } }
        try {
            runCurrent()
            assertEquals(1, camera.channels.size)
            networkLoss.send(Unit)
            advanceTimeBy(1_001)
            runCurrent()
            val completedOnLoss = attempt.isCompleted
            val releasesOnLoss = camera.releaseCount
            advanceTimeBy(20_000)
            runCurrent()
            val failure = attempt.await().exceptionOrNull() as WifiRemoteConnectException
            println("selected network lost during handshake: releasedAtOneSecond=$releasesOnLoss eventualFailure=${failure.failure}")
            assertTrue(completedOnLoss, "Selected network loss should retire the pending handshake")
            assertEquals(WifiRemoteFailure.NetworkLost, failure.failure)
        } finally { attempt.cancelAndJoin() }
    }

    @Test
    fun reviewRequestEventStreamFailureRetiresConnectionWithoutEscapingScope() = runTest {
        val request = Request()
        val camera = Camera()
        val uncaught = mutableListOf<Throwable>()
        val scope = CoroutineScope(backgroundScope.coroutineContext + CoroutineExceptionHandler { _, failure -> uncaught += failure })
        val automatic = AutomaticWifiRemoteConnector(
            { CameraWifiCredentials("camera", "test-password", null) },
            { request },
            { _, _, _ -> error("loss-aware opener required") },
            openCameraWithLoss = { _, _, sessionScope, _, lost -> camera.open(sessionScope, networkLost = lost) },
        )
        val registry = CameraSessionRegistry()
        val controller = WifiRemoteController(scope, registry, { _, _ -> error("manual") }, {}, {}, automatic)
        try {
            controller.connectAutomatically("camera")
            runCurrent()
            assertEquals(WifiRemotePhase.Ready, registry.get("camera")!!.wifiRemote.phase)
            request.channel.close(WifiRemoteConnectException(WifiRemoteFailure.NetworkLost))
            runCurrent()
            val state = registry.get("camera")!!.wifiRemote
            println("request stream failure: phase=${state.phase}, uncaught=${uncaught.map { (it as? WifiRemoteConnectException)?.failure }}, request closes=${request.closes}")
            assertEquals(emptyList(), uncaught)
            assertEquals(WifiRemoteFailure.NetworkLost, state.failure)
            assertEquals(1, request.closes)
        } finally { controller.closeAndJoin() }
    }

    @Test
    fun reviewLateConnectionAfterCancelThenLossLeavesReplacementLeaseIntact() = runTest {
        val oldCamera = Camera()
        val newCamera = Camera()
        val handoff = CompletableDeferred<Unit>()
        val requests = mutableListOf<Request>()
        var opens = 0
        val automatic = AutomaticWifiRemoteConnector(
            { CameraWifiCredentials("camera", "test-password", null) },
            { Request().also { requests += it } },
            { _, _, _ -> error("loss-aware opener required") },
            openCameraWithLoss = { _, _, scope, _, lost ->
                if (opens++ == 0) {
                    val old = oldCamera.open(scope, networkLost = lost)
                    withContext(NonCancellable) { handoff.await(); old }
                } else newCamera.open(scope, networkLost = lost)
            },
        )
        val first = async { automatic.open("camera", backgroundScope) {} }
        try {
            runCurrent()
            assertEquals(2, oldCamera.channels.size)
            first.cancel()
            runCurrent()
            assertEquals(0, requests.single().closes)
            requests.single().channel.send(CameraNetworkEvent.Lost("selected"))
            runCurrent()
            advanceTimeBy(1_001)
            runCurrent()
            assertTrue(first.isCompleted)
            assertEquals(1, requests.single().closes)
            val replacement = automatic.open("camera", backgroundScope) {}
            try {
                handoff.complete(Unit)
                runCurrent()
                assertEquals(listOf(1, 1), oldCamera.channels.map { it.closeCount })
                assertEquals(1, oldCamera.releaseCount)
                assertEquals(listOf(1, 0), requests.map { it.closes })
                assertEquals(listOf(0, 0), newCamera.channels.map { it.closeCount })
                assertTrue(replacement.isPtpOpen)
            } finally { replacement.close() }
        } finally { handoff.complete(Unit); first.cancelAndJoin() }
    }

    @Test
    fun automaticRequestLossFirstShouldAllowUserReconnect() = runTest {
        val gate = CompletableDeferred<Unit>()
        val camera = Camera().apply { eventCloseGate = gate; blockCloseResponse = true }
        val requests = mutableListOf<Request>()
        val networkLosses = mutableListOf<Channel<Unit>>()
        val automatic = AutomaticWifiRemoteConnector(
            { CameraWifiCredentials("camera", "test-password", null) },
            { Request().also { requests += it } },
            { _, _, scope ->
                val loss = Channel<Unit>(Channel.CONFLATED).also { networkLosses += it }
                camera.open(scope, browseOnly = true, networkLost = loss.receiveAsFlow())
            },
        )
        val registry = CameraSessionRegistry()
        val controller = WifiRemoteController(backgroundScope, registry, { _, _ -> error("manual") }, {}, {}, automatic)
        try {
            controller.connectAutomatically("camera")
            runCurrent()
            assertEquals(WifiRemotePhase.Ready, registry.get("camera")!!.wifiRemote.phase)
            assertTrue(requests.single().channel.trySend(CameraNetworkEvent.Lost("selected")).isSuccess)
            runCurrent()
            assertTrue(networkLosses.single().trySend(Unit).isSuccess)
            advanceTimeBy(20_000)
            runCurrent()
            val phase = registry.get("camera")!!.wifiRemote.phase
            val closes = camera.channels.map { it.closeCount }
            val closePackets = camera.operations.count { it.first == 1 && it.second == 0x1003 }
            val releases = camera.releaseCount
            controller.connectAutomatically("camera")
            runCurrent()
            println("automatic: phase=$phase, physical closes=$closes, CloseSession sends=$closePackets, releases=$releases, requests=${requests.size}, sockets=${camera.channels.size}")
            assertEquals(4, camera.channels.size, "User reconnect must not wait for the blocked old close")
        } finally {
            gate.complete(Unit)
            controller.closeAndJoin()
        }
    }

    @Test
    fun requestLossDuringPtpInitializationClosesWithoutCloseSession() = runTest {
        val gate = CompletableDeferred<Unit>()
        val camera = Camera().apply { blockOpenSession = 1; eventCloseGate = gate }
        val request = Request()
        val automatic = AutomaticWifiRemoteConnector(
            { CameraWifiCredentials("camera", "test-password", null) },
            { request },
            { _, _, _ -> error("loss-aware opener required") },
            openCameraWithLoss = { _, _, scope, _, lost -> camera.open(scope, networkLost = lost) },
        )
        val attempt = async { runCatching { automatic.open("camera", backgroundScope, WifiSessionPurpose.RemoteControl) {} } }
        try {
            runCurrent()
            assertTrue(camera.operations.any { it.second == 0x9210 })
            request.channel.send(CameraNetworkEvent.Unavailable)
            runCurrent()
            advanceTimeBy(1_001)
            runCurrent()
            assertTrue(attempt.isCompleted)
            assertEquals(WifiRemoteFailure.NetworkLost, (attempt.await().exceptionOrNull() as WifiRemoteConnectException).failure)
            assertEquals(0, camera.operations.count { it.second == 0x1003 })
            assertEquals(listOf(1, 1), camera.channels.map { it.closeCount })
            assertEquals(1, request.closes)
        } finally { gate.complete(Unit); attempt.cancelAndJoin() }
    }

    @Test
    fun selectedNetworkLossAfterNormalDisconnectStartsShouldBoundRetirement() = runTest {
        val gate = CompletableDeferred<Unit>()
        val camera = Camera().apply { eventCloseGate = gate }
        val networkLoss = Channel<Unit>(Channel.CONFLATED)
        val registry = CameraSessionRegistry()
        val controller = WifiRemoteController(backgroundScope, registry,
            { _, scope -> camera.open(scope, networkLost = networkLoss.receiveAsFlow()) }, {}, {})
        try {
            controller.connect("camera", "192.168.1.1")
            runCurrent()
            assertEquals(WifiRemotePhase.Ready, registry.get("camera")!!.wifiRemote.phase)
            controller.disconnect("camera")
            runCurrent()
            assertEquals(listOf(1, 1), camera.channels.map { it.closeCount })
            assertEquals(WifiRemotePhase.Closing, registry.get("camera")!!.wifiRemote.phase)
            assertTrue(networkLoss.trySend(Unit).isSuccess)
            advanceTimeBy(20_000)
            runCurrent()
            val phase = registry.get("camera")!!.wifiRemote.phase
            val releases = camera.releaseCount
            controller.connect("camera", "192.168.1.1")
            runCurrent()
            println("normal then loss: phase=$phase, releases=$releases, sockets=${camera.channels.size}")
            assertEquals(4, camera.channels.size, "Network loss during physical close must not keep the owner")
        } finally {
            gate.complete(Unit)
            controller.closeAndJoin()
        }
    }

    @Test
    fun selectedNetworkLossDuringGalleryModeSwitchShouldBoundRetirement() = runTest {
        val gate = CompletableDeferred<Unit>()
        val camera = Camera().apply { eventCloseGate = gate }
        val networkLoss = Channel<Unit>(Channel.CONFLATED)
        val registry = CameraSessionRegistry()
        val controller = WifiRemoteController(backgroundScope, registry,
            { _, scope -> camera.open(scope, networkLost = networkLoss.receiveAsFlow()) }, {}, {})
        try {
            controller.connect("camera", "192.168.1.1", WifiSessionPurpose.RemoteControl)
            runCurrent()
            val ready = registry.get("camera")!!.wifiRemote
            assertEquals(WifiRemotePhase.Ready, ready.phase)
            assertTrue(ready.canTransferImages)
            controller.browseDates("camera")
            runCurrent()
            assertTrue(registry.get("camera")!!.wifiRemote.photoBrowser.loading)
            assertEquals(listOf(1, 1), camera.channels.map { it.closeCount })
            assertTrue(networkLoss.trySend(Unit).isSuccess)
            advanceTimeBy(20_000)
            runCurrent()
            val phase = registry.get("camera")!!.wifiRemote.phase
            val releases = camera.releaseCount
            controller.connect("camera", "192.168.1.1", WifiSessionPurpose.RemoteControl)
            runCurrent()
            println("mode switch then loss: phase=$phase, releases=$releases, sockets=${camera.channels.size}")
            assertEquals(4, camera.channels.size, "Network loss during the gallery mode switch must not keep the owner")
        } finally {
            gate.complete(Unit)
            controller.closeAndJoin()
        }
    }

    @Test
    fun selectedSocketNetworkLossRetiresAtOneSecondDespiteBlockedEventClose() = runTest {
        val gate = CompletableDeferred<Unit>()
        val camera = Camera().apply { eventCloseGate = gate; blockCloseResponse = true }
        val networkLoss = Channel<Unit>(Channel.CONFLATED)
        val registry = CameraSessionRegistry()
        val controller = WifiRemoteController(backgroundScope, registry,
            { _, scope -> camera.open(scope, networkLost = networkLoss.receiveAsFlow()) }, {}, {})
        try {
            controller.connect("camera", "192.168.1.1")
            runCurrent()
            assertEquals(WifiRemotePhase.Ready, registry.get("camera")!!.wifiRemote.phase)
            assertTrue(networkLoss.trySend(Unit).isSuccess)
            runCurrent()
            assertEquals(listOf(1, 1), camera.channels.map { it.closeCount })
            assertEquals(0, camera.operations.count { it.first == 1 && it.second == 0x1003 })
            advanceTimeBy(999)
            runCurrent()
            assertEquals(0, camera.releaseCount)
            advanceTimeBy(1)
            runCurrent()
            assertEquals(1, camera.releaseCount)
            assertEquals(WifiRemoteFailure.NetworkLost, registry.get("camera")!!.wifiRemote.failure)
            controller.connect("camera", "192.168.1.1")
            runCurrent()
            assertEquals(4, camera.channels.size)
            assertEquals(WifiRemotePhase.Ready, registry.get("camera")!!.wifiRemote.phase)
            gate.complete(Unit)
            runCurrent()
            assertEquals(listOf(1, 1, 0, 0), camera.channels.map { it.closeCount })
        } finally {
            gate.complete(Unit)
            controller.closeAndJoin()
        }
    }

    @Test
    fun eventTcpConnectFailureShouldNotSerializeWithRawSocketClose() = runBlocking {
        val rawCloseStarted = CountDownLatch(1)
        val rawCloseRelease = CountDownLatch(1)
        val refused = ConnectException("fixture refused event TCP connect")
        val rawEventSocket = object : Socket() {
            override fun connect(endpoint: SocketAddress?, timeout: Int) { throw refused }
            override fun close() {
                rawCloseStarted.countDown()
                check(rawCloseRelease.await(10, TimeUnit.SECONDS))
            }
        }
        val sockets = object : SocketFactory() {
            override fun createSocket(): Socket = rawEventSocket
            override fun createSocket(host: String?, port: Int): Socket = error("unexpected overload")
            override fun createSocket(address: InetAddress?, port: Int): Socket = error("unexpected overload")
            override fun createSocket(host: String?, port: Int, local: InetAddress?, localPort: Int): Socket = error("unexpected overload")
            override fun createSocket(address: InetAddress?, port: Int, local: InetAddress?, localPort: Int): Socket = error("unexpected overload")
        }
        var commandCloses = 0
        var connects = 0
        val cleanupScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val opener = PtpIpSessionOpener(PtpIpConnectionFactory {
            if (connects++ != 0) return@PtpIpConnectionFactory CameraPtpIpConnection(
                AndroidCameraByteConnection.open(sockets, "192.168.1.1", 15740)
            )
            object : PtpIpPacketConnection {
                override suspend fun send(packet: PtpIpPacket) = Unit
                override suspend fun receive() = PtpIpPacket(
                    PtpIpHandshake.INIT_COMMAND_ACK,
                    number(1, 4) + ByteArray(16) + byteArrayOf(67, 0, 0, 0) + number(0x10000, 4),
                )
                override suspend fun close() { commandCloses++ }
            }
        }, cleanupScope)
        val opening = async { runCatching { opener.open(ByteArray(16), "AlphaGPS") } }
        try {
            assertTrue(withContext(Dispatchers.IO) { rawCloseStarted.await(5, TimeUnit.SECONDS) })
            withTimeout(1_000) { opening.join() }
            println("failed event TCP connect: command closes=$commandCloses, completed=${opening.isCompleted}")
            assertEquals(1, commandCloses, "Command channel should close independently of the event socket")
            assertTrue(opening.isCompleted)
            val failure = opening.await().exceptionOrNull() as WifiRemoteConnectException
            assertEquals(WifiRemoteFailure.NetworkConnectionFailed, failure.failure)
            assertEquals(refused.message, (failure.cause as ConnectException).message)
        } finally {
            rawCloseRelease.countDown()
            cleanupScope.cancel()
        }
    }
}
