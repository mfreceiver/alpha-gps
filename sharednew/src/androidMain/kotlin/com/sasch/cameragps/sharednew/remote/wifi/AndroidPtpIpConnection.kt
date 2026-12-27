package com.sasch.cameragps.sharednew.remote.wifi

import android.net.Network
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketException
import java.net.SocketTimeoutException
import java.util.concurrent.atomic.AtomicBoolean
import javax.net.SocketFactory

internal class AndroidPtpIpConnectionFactory(
    private val network: Network,
    private val host: String,
    private val port: Int = 15740,
) : PtpIpConnectionFactory {
    init { require(port in 1..65535) }

    override suspend fun connect(): PtpIpPacketConnection =
        CameraPtpIpConnection(AndroidCameraByteConnection.open(network.socketFactory, host, port))
}

internal class AndroidPtpIpConnection(socket: Socket) : PtpIpPacketConnection by
    CameraPtpIpConnection(AndroidCameraByteConnection(socket))

internal class AndroidCameraByteConnection(private val socket: Socket) : CameraByteConnection {
    private val readMutex = Mutex()
    private val readBuffer = ByteArray(16 * 1024)
    private val retired = AtomicBoolean(false)
    override val streamLost: Boolean get() = retired.get()

    override suspend fun write(bytes: ByteArray) = withContext(Dispatchers.IO) {
        try {
            if (retired.get()) throw CameraByteStreamClosed()
            socket.getOutputStream().write(bytes)
        } catch (failure: IOException) {
            throw CameraByteStreamClosed(failure)
        }
    }

    override suspend fun read(): ByteArray? {
        var consumed = false
        try {
            return withContext(Dispatchers.IO) {
                readMutex.withLock {
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val count = try { socket.getInputStream().read(readBuffer) }
                        catch (_: SocketTimeoutException) { continue }
                        catch (failure: IOException) { throw CameraByteStreamClosed(failure) }
                        if (count > 0) consumed = true
                        return@withLock if (count < 0) null else readBuffer.copyOf(count)
                    }
                    @Suppress("UNREACHABLE_CODE")
                    null
                }
            }
        } catch (cancelled: CancellationException) {
            if (consumed) {
                retired.set(true)
                // The owner publishes stream loss before closing the socket.
            }
            throw cancelled
        }
    }

    override suspend fun close() = withContext(NonCancellable + Dispatchers.IO) { socket.close() }

    companion object {
        suspend fun open(sockets: SocketFactory, host: String, port: Int): AndroidCameraByteConnection {
            var socket: Socket? = null
            try {
                return withContext(Dispatchers.IO) {
                    val opened = sockets.createSocket()
                    socket = opened
                    opened.connect(InetSocketAddress(host, port), 10_000)
                    opened.soTimeout = 1_000
                    AndroidCameraByteConnection(opened)
                }
            } catch (failure: Throwable) {
                // Socket.close may block in native code even under coroutine cancellation.
                // Transfer the failed socket to independent IO cleanup before reporting failure.
                socket?.let { failedSocket ->
                    CoroutineScope(Dispatchers.IO).launch {
                        try { failedSocket.close() } catch (_: Exception) { }
                    }
                }
                currentCoroutineContext().ensureActive()
                val causes = failure.causeChain().toList()
                if (failure is Exception && causes.none { it is CancellationException } &&
                    causes.any { it is IOException || it is SecurityException }) {
                    throw WifiRemoteConnectException(
                        cameraConnectFailure(failure),
                        failure
                    )
                }
                throw failure
            }
        }
    }
}

private val vpnSocketBindingDenied = Regex(
    """Binding socket to network \d+ failed: EPERM\b""", RegexOption.IGNORE_CASE,
)

private fun Throwable.causeChain(): Sequence<Throwable> {
    val visited = HashSet<Throwable>()
    return generateSequence(this) { it.cause }.takeWhile(visited::add)
}

internal fun cameraConnectFailure(cause: Throwable): WifiRemoteFailure {
    val blocked = cause.causeChain()
        .any { it is SocketException && vpnSocketBindingDenied.containsMatchIn(it.message.orEmpty()) }
    return if (blocked) WifiRemoteFailure.NetworkBlockedByVpn else WifiRemoteFailure.NetworkConnectionFailed
}
