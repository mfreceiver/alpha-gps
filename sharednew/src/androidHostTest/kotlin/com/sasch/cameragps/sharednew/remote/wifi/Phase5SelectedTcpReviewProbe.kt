package com.sasch.cameragps.sharednew.remote.wifi

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import java.net.ConnectException
import java.net.InetAddress
import java.net.Socket
import java.net.SocketAddress
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import javax.net.SocketFactory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class Phase5SelectedTcpReviewProbe : WifiLoggingTest() {
    @Test
    fun selectedNetworkLossRetiresAutomaticOpenWhileTcpConnectIsBlocked() = runBlocking {
        val entered = CompletableDeferred<Unit>()
        val unblock = CountDownLatch(1)
        val selectedLoss = Channel<Unit>(Channel.CONFLATED)
        val socket = object : Socket() {
            override fun connect(endpoint: SocketAddress?, timeout: Int) {
                entered.complete(Unit)
                check(unblock.await(8, TimeUnit.SECONDS))
                throw ConnectException("fixture TCP connect interrupted")
            }
            override fun close() = Unit
        }
        val factory = object : SocketFactory() {
            override fun createSocket(): Socket = socket
            override fun createSocket(host: String?, port: Int): Socket = error("unexpected overload")
            override fun createSocket(address: InetAddress?, port: Int): Socket = error("unexpected overload")
            override fun createSocket(host: String?, port: Int, local: InetAddress?, localPort: Int): Socket = error("unexpected overload")
            override fun createSocket(address: InetAddress?, port: Int, local: InetAddress?, localPort: Int): Socket = error("unexpected overload")
        }
        val events = Channel<CameraNetworkEvent<String>>(Channel.UNLIMITED)
        events.trySend(CameraNetworkEvent.Ready("selected", "192.168.1.1"))
        var requestCloses = 0
        var selectedReleases = 0
        val automatic = AutomaticWifiRemoteConnector(
            { CameraWifiCredentials("camera", "test-password", null) },
            { object : CameraNetworkRequest<String> {
                override val events = events.receiveAsFlow()
                override fun close() { requestCloses++; events.close() }
            } },
            { _, _, _ -> error("loss-aware opener required") },
            openCameraWithLoss = { _, host, scope, _, _ ->
                openSonyWifiSession(
                    { CameraPtpIpConnection(AndroidCameraByteConnection.open(factory, host, 15740)) },
                    scope, host, { error("unexpected HTTP open") }, { error("unexpected store write") },
                    { null }, { _, _ -> null }, selectedLoss.receiveAsFlow(),
                    releaseNetwork = { selectedReleases++ },
                )
            },
        )
        val opening = async { runCatching { automatic.open("camera", this) {} } }
        val timely = try {
            withTimeout(2_000) { entered.await() }
            selectedLoss.send(Unit)
            withTimeoutOrNull(1_500) { opening.await() } != null
        } finally {
            println("before TCP unblock: completed=${opening.isCompleted}, request closes=$requestCloses, selected releases=$selectedReleases")
            unblock.countDown()
        }
        val failure = withTimeout(2_000) { opening.await() }.exceptionOrNull() as WifiRemoteConnectException
        println("after TCP unblock: failure=${failure.failure}, request closes=$requestCloses, selected releases=$selectedReleases")
        assertEquals(WifiRemoteFailure.NetworkLost, failure.failure)
        assertEquals(1, requestCloses)
        assertEquals(1, selectedReleases)
        assertTrue(timely, "Selected network loss should return before the blocked TCP connect finishes")
    }
}
