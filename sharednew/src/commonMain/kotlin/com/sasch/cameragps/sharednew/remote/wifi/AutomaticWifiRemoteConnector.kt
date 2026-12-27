package com.sasch.cameragps.sharednew.remote.wifi

import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.selects.select

internal sealed interface CameraNetworkEvent<out N> {
    data class Available<N>(val network: N) : CameraNetworkEvent<N>
    data class Ready<N>(val network: N, val host: String) : CameraNetworkEvent<N>
    data class Lost<N>(val network: N) : CameraNetworkEvent<N>
    data object Unavailable : CameraNetworkEvent<Nothing>
}

internal interface CameraNetworkRequest<N> {
    val events: Flow<CameraNetworkEvent<N>>
    fun close()
}

/**
 * Platform radio state, injected so the common logic stays testable: checked at the very start of
 * an automatic attempt, before any BLE traffic wakes the camera's Wi-Fi. Defaults keep every
 * precondition satisfied, so a null or default implementation never blocks the flow.
 */
internal interface WifiPreconditions {
    suspend fun isWifiEnabled(): Boolean = true

    /** Android <= 32 refuses Wi-Fi joins while location services are off (see AndroidCameraNetworkRequest). */
    suspend fun isLocationEnabled(): Boolean = true
}

/** Owns the OS network request until the camera session has finished releasing its controls. */
internal class AutomaticWifiRemoteConnector<N>(
    private val prepare: suspend (String) -> CameraWifiCredentials?,
    private val request: (CameraWifiCredentials) -> CameraNetworkRequest<N>,
    private val openCamera: suspend (N, String, CoroutineScope) -> WifiRemoteConnection,
    private val joinTimeoutMs: Long = 60_000,
    private val preconditions: WifiPreconditions? = null,
    private val openCameraWithPurpose: (suspend (N, String, CoroutineScope, WifiSessionPurpose) -> WifiRemoteConnection)? = null,
    private val openCameraWithLoss: (suspend (N, String, CoroutineScope, WifiSessionPurpose, Flow<Unit>) -> WifiRemoteConnection)? = null,
) : WifiAutomaticConnector {
    /** The controller checks these before publishing a phase or claiming BLE controls. */
    override val phonePreconditions: WifiPreconditions? get() = preconditions

    override suspend fun open(
        identifier: String,
        scope: CoroutineScope,
        onPhase: (WifiRemotePhase) -> Unit,
    ): WifiRemoteConnection = open(identifier, scope, WifiSessionPurpose.Browse, onPhase)

    override suspend fun open(
        identifier: String,
        scope: CoroutineScope,
        purpose: WifiSessionPurpose,
        onPhase: (WifiRemotePhase) -> Unit,
    ): WifiRemoteConnection {
        // Fail before any BLE wake-up or phase is published: a disabled phone Wi-Fi makes the
        // whole attempt pointless, so the camera must not be needlessly woken first.
        if (preconditions?.isWifiEnabled() == false) {
            throw WifiRemoteConnectException(WifiRemoteFailure.WifiDisabled)
        }
        if (preconditions?.isLocationEnabled() == false) {
            throw WifiRemoteConnectException(WifiRemoteFailure.LocationServicesRequired)
        }
        onPhase(WifiRemotePhase.PreparingCamera)
        val requested = request(prepare(identifier)
            ?: throw WifiRemoteConnectException(WifiRemoteFailure.CameraSetupFailed))
        var connection: WifiRemoteConnection? = null
        var opening: Deferred<WifiRemoteConnection>? = null
        val requestLost = MutableStateFlow(false)
        val networkScope = CoroutineScope(scope.coroutineContext + SupervisorJob())
        try {
            onPhase(WifiRemotePhase.AwaitingNetworkApproval)
            var available = false
            var selected: N? = null
            val readySignal = CompletableDeferred<CameraNetworkEvent.Ready<N>>()
            networkScope.launch(start = CoroutineStart.UNDISPATCHED) {
                try {
                    requested.events.collect { event ->
                        when (event) {
                            is CameraNetworkEvent.Available -> if (!readySignal.isCompleted) {
                                available = true
                                onPhase(WifiRemotePhase.JoiningNetwork)
                            }
                            is CameraNetworkEvent.Ready -> if (!readySignal.isCompleted) {
                                selected = event.network
                                readySignal.complete(event)
                            }
                            is CameraNetworkEvent.Lost -> if (!readySignal.isCompleted) {
                                readySignal.completeExceptionally(WifiRemoteConnectException(WifiRemoteFailure.NetworkLost))
                            } else if (event.network == selected) {
                                requestLost.value = true
                                connection?.networkLost()
                            }
                            CameraNetworkEvent.Unavailable -> if (!readySignal.isCompleted) {
                                readySignal.completeExceptionally(WifiRemoteConnectException(WifiRemoteFailure.NetworkJoinFailed))
                            } else {
                                requestLost.value = true
                                connection?.networkLost()
                            }
                        }
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Throwable) {
                    if (!readySignal.isCompleted) readySignal.completeExceptionally(failure)
                    else {
                        requestLost.value = true
                        connection?.networkLost()
                    }
                }
            }
            val ready = withTimeoutOrNull(joinTimeoutMs) { readySignal.await() }
                ?: throw WifiRemoteConnectException(if (available) WifiRemoteFailure.CameraAddressUnavailable
                    else WifiRemoteFailure.NetworkJoinFailed)
            if (requestLost.value) throw WifiRemoteConnectException(WifiRemoteFailure.NetworkLost)
            onPhase(WifiRemotePhase.OpeningSession)
            val openingTask = networkScope.async {
                val result = openCameraWithLoss?.invoke(ready.network, ready.host, scope, purpose, requestLost.filter { it }.map { Unit })
                    ?: openCameraWithPurpose?.invoke(ready.network, ready.host, scope, purpose)
                    ?: openCamera(ready.network, ready.host, scope)
                if (requestLost.value || !currentCoroutineContext().isActive) {
                    if (requestLost.value) result.networkLost()
                    withContext(NonCancellable) { result.close() }
                    currentCoroutineContext().ensureActive()
                    throw WifiRemoteConnectException(WifiRemoteFailure.NetworkLost)
                }
                connection = result
                result
            }
            opening = openingTask
            val lost = networkScope.async { requestLost.first { it } }
            val opened = try {
                select {
                    openingTask.onAwait { it }
                    lost.onAwait {
                        throw WifiRemoteConnectException(WifiRemoteFailure.NetworkLost)
                    }
                }
            } finally { lost.cancel() }
            connection = opened
            yield() // Let already-delivered network callbacks retire the session before handoff.
            if (requestLost.value) {
                opened.networkLost()
                throw WifiRemoteConnectException(WifiRemoteFailure.NetworkLost)
            }
            return object : WifiRemoteConnection by opened {
                override val lost = merge(opened.lost, requestLost.filter { it }.map { Unit })
                override suspend fun close() {
                    try { opened.close() } finally { networkScope.cancel(); requested.close() }
                }
            }
        } catch (failure: Throwable) {
            withContext(NonCancellable) {
                try {
                    opening?.let { task ->
                        task.cancel()
                        if (!task.isCompleted) {
                            val loss = networkScope.async { requestLost.first { it } }
                            try {
                                select<Unit> {
                                    task.onJoin { }
                                    loss.onAwait { withTimeoutOrNull(1_000) { task.join() } }
                                }
                            } finally { loss.cancel() }
                        }
                    }
                    connection?.close()
                } finally { networkScope.cancel(); requested.close() }
            }
            throw failure
        }
    }
}
