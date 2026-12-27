package com.sasch.cameragps.sharednew.remote.wifi

import com.diamondedge.logging.logging
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Duration.Companion.milliseconds
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

// A failed native connect may still own a socket after its bounded error cleanup.
// The opener waits for it alongside the already established channels on cancellation.
internal class PendingConnectCleanup : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<PendingConnectCleanup>
    val tasks = mutableListOf<Deferred<*>>()
}

/** Native socket implementation must bind both connections to the selected camera network. */
internal interface PtpIpPacketConnection : PtpIpCommandTransport {
    suspend fun close()
    override suspend fun closeAfterStreamLoss() = close()
}

internal fun interface PtpIpConnectionFactory {
    suspend fun connect(): PtpIpPacketConnection
}

/** Queue and session cleanup can race; both share one physical close. */
private class OwnedPacketConnection(private val delegate: PtpIpPacketConnection) :
    PtpIpPacketConnection by delegate {
    private val closeMutex = Mutex()
    private var closed = false

    override suspend fun close() = withContext(NonCancellable) {
        closeMutex.withLock {
            if (!closed) {
                closed = true
                delegate.close()
            }
        }
    }

    override suspend fun closeAfterStreamLoss() = close()
}

// The detached job owns these connections until all physical closes finish, even if
// the caller stops waiting. Each channel must be able to close independently.
private fun closeConnections(
    scope: CoroutineScope,
    connections: List<PtpIpPacketConnection>,
    pending: List<Deferred<*>> = emptyList(),
): Deferred<Unit> {
    val cleanupJob = SupervisorJob()
    val cleanupScope = CoroutineScope(scope.coroutineContext + cleanupJob)
    val cleanup = cleanupScope.async {
        (connections.map { connection ->
            async { try { connection.close() } catch (_: Exception) { } }
        } + pending).awaitAll()
        Unit
    }
    cleanup.invokeOnCompletion { cleanupJob.cancel() }
    return cleanup
}

internal class PtpIpOpenedSession(
    val camera: PtpIpCommandAck,
    val commands: PtpIpCommandQueue,
    private val commandConnection: PtpIpPacketConnection,
    val eventConnection: PtpIpPacketConnection,
    private val scope: CoroutineScope,
) {
    private val sonyInitializer = SonyPtpInitializer(commands)
    private val loss = CompletableDeferred<Unit>()
    val events = PtpIpEventMonitor(eventConnection, scope) {
        loss.complete(Unit)
        commands.close()
    }
    val streamLoss = merge(
        events.isClosed.filter { it }.map { "event" },
        commands.streamClosed.filter { it }.map { "command" },
    )
    private val closeMutex = Mutex()
    private var closing = false
    private val closed = CompletableDeferred<Unit>()
    private val commandLossWatcher: Job

    init {
        commandLossWatcher = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            commands.streamClosed.first { it }
            loss.complete(Unit)
        }
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            streamLoss.first()
            close()
        }
    }

    suspend fun readCapabilities(): PtpIpCapabilityResult = PtpIpCapabilityReader(commands).read()
    suspend fun initializeSony(purpose: SonySessionPurpose = SonySessionPurpose.RemoteShooting): SonyPtpInitializationResult =
        sonyInitializer.initialize(purpose)

    fun networkLost() {
        loss.complete(Unit)
        commands.close()
    }

    suspend fun close() {
        val shouldClose = closeMutex.withLock {
            if (closing) false else { closing = true; true }
        }
        if (!shouldClose) {
            closed.await(); return
        }
        withContext(NonCancellable) {
            try {
                try {
                    sonyInitializer.closeRemoteSession()
                } finally {
                    commands.close()
                    events.close()
                    val cleanup = closeConnections(scope, listOf(eventConnection, commandConnection))
                    select<Unit> {
                        cleanup.onAwait { }
                        loss.onAwait {
                            withTimeoutOrNull(1_000.milliseconds) { cleanup.await() }
                        }
                    }
                }
            } finally {
                commandLossWatcher.cancel()
                closed.complete(Unit)
            }
        }
    }
}

/** Opens the two PTP/IP channels. Sony SDIO negotiation still follows this handshake. */
internal class PtpIpSessionOpener(
    private val connectionFactory: PtpIpConnectionFactory,
    private val scope: CoroutineScope,
    private val timeoutMs: Long = 20_000,
    private val networkLost: StateFlow<Boolean>? = null,
) {
    private val log = logging("PtpIpSessionOpener")

    suspend fun open(clientGuid: ByteArray, clientName: String): PtpIpOpenedSession? {
        val pendingConnectCleanup = PendingConnectCleanup()
        var command: PtpIpPacketConnection? = null
        var event: PtpIpPacketConnection? = null
        var cancelledOpening = false
        try {
            val ack = withTimeoutOrNull(timeoutMs.milliseconds) {
                log.i { "Wi-Fi PTP opening command channel" }
                val commandChannel = OwnedPacketConnection(withContext(pendingConnectCleanup) { connectionFactory.connect() }).also { command = it }
                log.i { "Wi-Fi PTP sending command handshake" }
                commandChannel.send(PtpIpHandshake.commandRequest(clientGuid, clientName))
                val response = PtpIpHandshake.parseCommandAck(commandChannel.receive())
                log.i { "Wi-Fi PTP command acknowledged; opening event channel" }

                val eventChannel = OwnedPacketConnection(withContext(pendingConnectCleanup) { connectionFactory.connect() }).also { event = it }
                eventChannel.send(PtpIpHandshake.eventRequest(response.connectionNumber))
                require(eventChannel.receive().type == PtpIpHandshake.INIT_EVENT_ACK)
                log.i { "Wi-Fi PTP event handshake acknowledged" }
                response
            } ?: return null
            val commandChannel = checkNotNull(command)
            val session = PtpIpOpenedSession(
                ack, PtpIpCommandQueue(commandChannel, scope), commandChannel, checkNotNull(event), scope,
            )
            command = null
            event = null
            return session
        } catch (cancelled: CancellationException) {
            log.i { "Wi-Fi PTP opening cancelled: ${cancelled.message}" }
            // Ordinary cancellation keeps network leases until partial channels are closed.
            // A later network loss may still transfer the cleanup to the detached owner.
            cancelledOpening = true
            throw cancelled
        } catch (failure: WifiRemoteConnectException) {
            log.w { "Wi-Fi PTP connection failed: ${failure.failure}; cause=${failure.cause}" }
            log.i { "Wi-Fi PTP connection category: vpnBlocked=${failure.failure == WifiRemoteFailure.NetworkBlockedByVpn}" }
            throw failure
        } catch (failure: Exception) {
            log.w { "Wi-Fi PTP handshake failed: ${failure.message}" }
            return null
        } finally {
            if (event != null || command != null || pendingConnectCleanup.tasks.isNotEmpty()) {
                val cleanup = closeConnections(scope, listOfNotNull(event, command))
                suspend fun awaitCancelledCleanup() = withContext(NonCancellable) {
                    val all = closeConnections(scope, emptyList(), listOf(cleanup) + pendingConnectCleanup.tasks)
                    if (networkLost != null) coroutineScope {
                        val loss = async { networkLost.first { it } }
                        try {
                            select<Unit> {
                                all.onAwait { }
                                loss.onAwait { withTimeoutOrNull(1_000.milliseconds) { all.await() } }
                            }
                        } finally { loss.cancel() }
                    } else withTimeoutOrNull(1_000.milliseconds) { all.await() }
                }
                if (cancelledOpening) {
                    awaitCancelledCleanup()
                } else {
                    try {
                        withTimeoutOrNull(1_000.milliseconds) { cleanup.await() }
                        currentCoroutineContext().ensureActive()
                    } catch (cancelled: CancellationException) {
                        awaitCancelledCleanup()
                        throw cancelled
                    }
                }
            }
        }
    }
}
