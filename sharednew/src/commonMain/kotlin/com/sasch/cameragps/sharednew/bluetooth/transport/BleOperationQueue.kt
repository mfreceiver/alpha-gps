package com.sasch.cameragps.sharednew.bluetooth.transport

import com.diamondedge.logging.logging
import com.sasch.cameragps.sharednew.bluetooth.SonyBluetoothConstants
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withTimeoutOrNull

/**
 * A single BLE operation to be executed sequentially on one device.
 */
sealed interface BleOperation {
    data class Write(val characteristicUuid: String, val value: ByteArray) : BleOperation
    data class Read(val characteristicUuid: String) : BleOperation
    data class Subscribe(val characteristicUuid: String, val enable: Boolean) : BleOperation
    data object DiscoverServices : BleOperation
    data class RequestMtu(val mtu: Int) : BleOperation
}

fun BleOperation.isLocationWrite(): Boolean = this is BleOperation.Write &&
    characteristicUuid.equals(SonyBluetoothConstants.CHARACTERISTIC_UUID, ignoreCase = true)

sealed interface BleOperationResult {
    data class Success(val value: ByteArray? = null) : BleOperationResult
    data class Failure(val status: BleOperationStatus) : BleOperationResult
    data object Timeout : BleOperationResult
    data object NotInitiated : BleOperationResult
    data object Cancelled : BleOperationResult
}

/**
 * Identity of one queued operation, shared by its initiator, response and observers.
 * A transport must close the originating handle if a required handshake request is
 * accepted but left unanswered.
 */
class BleOperationToken(val isRequiredHandshakeStep: Boolean = false)

/**
 * How [BleOperationQueue.onTransportEvent] routed one transport event to the lane's pending
 * operation, so its caller can tell the three cases apart.
 */
sealed interface BleTransportRouting {
    /** The event answered [operation]: the lane was waiting on it and has now its result. */
    data class Matched(val operation: BleOperation, val binding: Any? = null) : BleTransportRouting

    /**
     * The event repeats the answer of [operation], which the lane still holds until its
     * worker wakes. It completed nothing and must not be routed as a new answer.
     */
    data class Duplicate(val operation: BleOperation) : BleTransportRouting

    /** The event answers nothing the lane waits on. */
    data object None : BleTransportRouting
}

/**
 * Serializes all BLE operations per device onto a single lane.
 *
 * BLE stacks allow only one outstanding GATT operation per connection; before
 * this queue existed, handshake writes, the periodic location loop, the remote
 * probe loop and shutter commands all wrote concurrently and collided
 * (surfacing as GATT status 201 "device busy" on Android).
 *
 * Each device gets a lane: an unbounded channel plus a worker coroutine that
 * initiates one operation at a time via [BlePeripheralTransport] and suspends
 * until the matching completion event arrives (or the timeout fires).
 * Completion matching happens in [onTransportEvent], which the orchestrator
 * calls for every transport event before any other routing.
 *
 * All state is confined to [scope]'s dispatcher (Main.immediate on both
 * platforms) — no locks needed.
 */
class BleOperationQueue(
    private val transport: BlePeripheralTransport,
    private val scope: CoroutineScope,
    private val operationTimeoutMs: Long = DEFAULT_OPERATION_TIMEOUT_MS,
    private val discoveryTimeoutMs: Long = DEFAULT_DISCOVERY_TIMEOUT_MS,
    private val mtuTimeoutMs: Long = DEFAULT_MTU_TIMEOUT_MS,
    /**
     * Recheck eligibility at execution time: queued location packets may have become obsolete.
     * [binding] is the opaque tag the enqueueing caller attached to the operation (see
     * [execute]), so a caller can drop work whose owner was replaced while it waited; a dropped
     * operation is handed back to its caller as [BleOperationResult.Cancelled] and never reaches
     * the transport or the observers.
     */
    private val shouldExecute: (String, BleOperation, Any?) -> Boolean = { _, _, _ -> true },
    /**
     * Observer of the outcome of every operation reported to [onOperationStarted], at most
     * once per [BleOperationToken]: the transport's answer (told the moment it is matched,
     * before the caller resumes), [BleOperationResult.NotInitiated] or
     * [BleOperationResult.Timeout]. A lane torn down under a started operation (a disconnect,
     * [cancelOperations], [shutdown]) ends it as [BleOperationResult.Cancelled] for its caller
     * alone: that teardown is never reported here, however soon the caller resumes.
     *
     * Must not throw or block. Whatever it throws, a [CancellationException] included, is
     * swallowed: an observer is diagnostics and can neither break the lane nor strand a waiter.
     */
    private val onOperationFinished: (String, BleOperation, BleOperationResult, BleOperationToken) -> Unit = { _, _, _, _ -> },
    /**
     * Observer for every operation the queue hands to the transport, after [shouldExecute].
     * Each token gets at most one start and at most one [onOperationFinished] with the same
     * [BleOperationToken]; a lane torn down under the operation may leave it without that
     * finish notification. Parked work that was dropped or skipped is never reported.
     *
     * Must not throw or block. Whatever it throws, a [CancellationException] included, is
     * swallowed: an observer is diagnostics and can neither break the lane nor strand a waiter.
     */
    private val onOperationStarted: (String, BleOperation, BleOperationToken) -> Unit = { _, _, _ -> },
) {
    private val log = logging("BleOperationQueue")

    private fun notifyFinished(
        identifier: String,
        operation: BleOperation,
        result: BleOperationResult,
        token: BleOperationToken,
    ) {
        try {
            onOperationFinished(identifier, operation, result, token)
        } catch (_: Exception) {
            // Observers are diagnostics only. Nothing they throw — not even a CancellationException,
            // which would end this coroutine as if it had been cancelled — may reach the lane.
        }
    }

    private fun notifyStarted(identifier: String, operation: BleOperation, token: BleOperationToken) {
        try {
            onOperationStarted(identifier, operation, token)
        } catch (_: Exception) {
            // Observers are diagnostics only. Nothing they throw — not even a CancellationException,
            // which would end this coroutine as if it had been cancelled — may reach the lane.
        }
    }

    private class QueuedOperation(
        var operation: BleOperation,
        val binding: Any? = null,
        var locationCanSend: (() -> Boolean)? = null,
        requiredHandshakeStep: Boolean = false,
    ) {
        val token = BleOperationToken(requiredHandshakeStep)
        val result: CompletableDeferred<BleOperationResult> = CompletableDeferred()

        /** Set with the one report of this operation's outcome; a later report tells nothing. */
        var reported = false
        var callerJob: Job? = null
    }

    /** Tells the observers [result] unless they already have this operation's outcome. */
    private fun QueuedOperation.report(identifier: String, result: BleOperationResult) {
        if (reported) return
        reported = true
        notifyFinished(identifier, operation, result, token)
    }

    private inner class DeviceLane(val identifier: String) {
        val channel = Channel<QueuedOperation>(Channel.UNLIMITED) {
            it.result.complete(BleOperationResult.Cancelled)
        }
        var pending: QueuedOperation? = null
        var parkedLocation: QueuedOperation? = null

        val worker: Job = scope.launch {
            try {
                for (queued in channel) {
                    if (parkedLocation === queued) parkedLocation = null
                    pending = queued
                    runOperation(queued)
                    pending = null
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                log.e(e) { "BLE operation lane failed for $identifier" }
            } finally {
                if (lanes[identifier] === this@DeviceLane) lanes.remove(identifier)
                close()
            }
        }

        private suspend fun runOperation(queued: QueuedOperation) {
            if (queued.result.isCompleted) return // cancelled while parked

            val operation = queued.operation
            fun eligible() = queued.locationCanSend?.invoke() != false &&
                shouldExecute(identifier, operation, queued.binding)
            if (!eligible()) {
                queued.result.complete(BleOperationResult.Cancelled)
                return
            }

            log.d { "${operation.describe()} on $identifier: initiating" }
            notifyStarted(identifier, operation, queued.token)
            val initiated = try {
                if (operation is BleOperation.RequestMtu) {
                    transport.initiateMtuRequest(identifier, operation.mtu)
                } else {
                    transport.initiateOperation(identifier, operation, queued.token) {
                        queued.callerJob?.isActive != false && eligible()
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                log.w(e) { "Transport threw initiating ${operation.describe()} on $identifier" }
                false
            }
            if (!initiated) {
                log.w { "Could not initiate ${operation.describe()} on $identifier" }
                queued.report(identifier, BleOperationResult.NotInitiated)
                queued.result.complete(BleOperationResult.NotInitiated)
                return
            }

            try {
                val result = if (queued.token.isRequiredHandshakeStep) {
                    queued.result.await() // the deadline started at enqueue
                } else {
                    withTimeoutOrNull(timeoutFor(operation)) { queued.result.await() }
                }
                if (result == null) {
                    timeout(queued)
                } else {
                    log.d { "${operation.describe()} on $identifier: ${result.describe()}" }
                }
            } finally {
                if (operation is BleOperation.Read) {
                    transport.finishRead(identifier, operation.characteristicUuid)
                }
            }
        }

        fun timeout(queued: QueuedOperation) {
            if (queued.result.isCompleted || queued.reported) return
            val inFlight = pending === queued
            log.w { "${queued.operation.describe()} on $identifier timed out (inFlight=$inFlight)" }
            if (inFlight) {
                if (!queued.token.isRequiredHandshakeStep && queued.operation.isLocationWrite()) {
                    transport.retireUnansweredOperation(identifier, queued.token)
                }
                if (queued.token.isRequiredHandshakeStep) {
                    transport.retireUnansweredOperation(identifier, queued.token)
                    if (lanes[identifier] === this) lanes.remove(identifier)
                    channel.cancel() // no parked operation may use this handle
                }
                queued.report(identifier, BleOperationResult.Timeout)
            }
            queued.result.complete(BleOperationResult.Timeout)
        }

        fun close() {
            channel.cancel()
            parkedLocation = null
            pending?.result?.complete(BleOperationResult.Cancelled)
        }
    }

    private val lanes = mutableMapOf<String, DeviceLane>()

    /**
     * Enqueue [op] and suspend until it completes, fails, times out or is cancelled.
     *
     * [binding] is an opaque tag for [shouldExecute]: the caller can attach the owner the
     * operation was queued for, and the queue then rechecks it at execution time. It never
     * reaches the observers and takes no part in completion matching.
     */
    suspend fun execute(identifier: String, op: BleOperation, binding: Any? = null): BleOperationResult =
        awaitOperation(identifier, QueuedOperation(op, binding))

    /** A required setup step has a deadline from enqueue, including time spent waiting on the lane. */
    internal suspend fun executeRequired(
        identifier: String,
        op: BleOperation,
        round: Any,
    ): BleOperationResult = awaitOperation(identifier, QueuedOperation(op, round, requiredHandshakeStep = true))

    private suspend fun awaitOperation(identifier: String, queued: QueuedOperation): BleOperationResult {
        if (!scope.isActive) return BleOperationResult.Cancelled
        queued.callerJob = currentCoroutineContext()[Job]
        val lane = laneFor(identifier)
        val deadline = if (queued.token.isRequiredHandshakeStep) {
            scope.launch(start = CoroutineStart.UNDISPATCHED) {
                delay(operationTimeoutMs)
                lane.timeout(queued)
            }.also { job -> queued.result.invokeOnCompletion { job.cancel() } }
        } else null
        if (!lane.channel.trySend(queued).isSuccess) {
            deadline?.cancel()
            return BleOperationResult.Cancelled
        }
        return try { queued.result.await() }
        catch (cancelled: CancellationException) {
            // Drop parked work, but drain an accepted GATT request before advancing the lane.
            if (lane.pending !== queued) queued.result.cancel()
            throw cancelled
        }
    }

    /**
     * Fire-and-forget enqueue. Returns `false` if the operation could not be queued.
     * [binding] has the same meaning as in [execute].
     */
    fun enqueue(identifier: String, op: BleOperation, binding: Any? = null): Boolean {
        return scope.isActive &&
            laneFor(identifier).channel.trySend(QueuedOperation(op, binding)).isSuccess
    }

    /** Replace a parked location without adding channel entries or disturbing control command order. */
    internal fun enqueueLatestLocation(identifier: String, op: BleOperation.Write, canSend: () -> Boolean): Boolean {
        if (!scope.isActive) return false
        val lane = laneFor(identifier)
        lane.parkedLocation?.let {
            it.operation = op
            it.locationCanSend = canSend
            return true
        }
        val queued = QueuedOperation(op, locationCanSend = canSend)
        lane.parkedLocation = queued
        if (lane.channel.trySend(queued).isSuccess) return true
        lane.parkedLocation = null
        return false
    }

    /**
     * Completion matching. Must be called for EVERY transport event, before the
     * event is routed anywhere else, from the orchestrator's single collection coroutine:
     * this method reads and writes the lanes' state there, without locks.
     * Returns how the event routed, so callers can distinguish different
     * commands written to the same characteristic (e.g. acquire/release) and can drop a
     * repeat of an answer the queue already accepted.
     *
     * Only the callback that completes an operation's wait matches it. The lane keeps the
     * operation until its worker wakes, so a duplicate callback for the same characteristic
     * arriving in between would still look like a match; it completed nothing and returns
     * [BleTransportRouting.Duplicate] instead.
     *
     * A matched callback is also what tells [onOperationFinished]: the answer is that
     * operation's result from the moment the queue accepts it, whether or not the worker
     * (or the link) is still there when it would otherwise be reported. That report happens
     * before the waiter is woken: an immediate dispatcher resumes the waiter inside
     * [CompletableDeferred.complete], and a step that triggers Ready must already be in the
     * summary that Ready seals.
     */
    fun onTransportEvent(event: BleTransportEvent): BleTransportRouting {
        if (event is BleTransportEvent.Disconnected) {
            cancelOperations(event.identifier, "disconnected")
            return BleTransportRouting.None
        }
        val pending = lanes[event.identifier.uppercase()]?.pending
        val result = when (event) {
            is BleTransportEvent.OperationCompleted -> {
                if (pending == null || pending.token !== event.token || !event.answer.answers(pending.operation)) {
                    log.d { "Ignoring ATT response without its in-flight operation" }
                    return BleTransportRouting.None
                }
                event.answer.toResult()
            }
            is BleTransportEvent.MtuChanged -> {
                if (pending?.operation !is BleOperation.RequestMtu) return BleTransportRouting.None
                event.status.toResult()
            }
            is BleTransportEvent.AttResponse -> {
                log.d { "Ignoring unowned ATT response" }
                return BleTransportRouting.None
            }
            else -> return BleTransportRouting.None
        }
        checkNotNull(pending)
        if (pending.reported) {
            log.d { "Ignoring duplicate BLE operation response" }
            return BleTransportRouting.Duplicate(pending.operation)
        }
        pending.report(event.identifier, result)
        pending.result.complete(result)
        return BleTransportRouting.Matched(pending.operation, pending.binding)
    }

    /**
     * Fail the pending operation and drain all parked operations for [identifier].
     */
    fun cancelOperations(identifier: String, reason: String) {
        val lane = lanes.remove(identifier.uppercase()) ?: return
        log.d { "Cancelling BLE operations for $identifier: $reason" }
        lane.close()
        lane.worker.cancel()
    }

    fun shutdown(reason: String) {
        lanes.keys.toList().forEach { cancelOperations(it, reason) }
    }

    // ---- internals ----

    private fun laneFor(identifier: String): DeviceLane {
        val id = identifier.uppercase()
        return lanes.getOrPut(id) { DeviceLane(id) }
    }

    private fun timeoutFor(op: BleOperation): Long = when (op) {
        is BleOperation.DiscoverServices -> discoveryTimeoutMs
        is BleOperation.RequestMtu -> mtuTimeoutMs
        else -> operationTimeoutMs
    }

    private fun BleTransportEvent.AttResponse.toResult(): BleOperationResult = when (this) {
        is BleTransportEvent.ServicesDiscovered ->
            if (success) BleOperationResult.Success() else BleOperationResult.Failure(BleOperationStatus.Failure)
        is BleTransportEvent.CharacteristicRead ->
            if (status == BleOperationStatus.Success) BleOperationResult.Success(value) else status.toResult()
        is BleTransportEvent.CharacteristicWritten -> status.toResult()
        is BleTransportEvent.SubscriptionChanged -> status.toResult()
    }

    private fun BleOperationStatus.toResult(): BleOperationResult = when (this) {
        BleOperationStatus.Success -> BleOperationResult.Success()
        else -> BleOperationResult.Failure(this)
    }

    private fun BleOperation.describe(): String = when (this) {
        is BleOperation.Write -> "Write($characteristicUuid)"
        is BleOperation.Read -> "Read($characteristicUuid)"
        is BleOperation.Subscribe -> "Subscribe($characteristicUuid, enable=$enable)"
        is BleOperation.DiscoverServices -> "DiscoverServices"
        is BleOperation.RequestMtu -> "RequestMtu($mtu)"
    }

    private fun BleOperationResult.describe(): String = when (this) {
        is BleOperationResult.Success -> "Success"
        is BleOperationResult.Failure -> "Failure($status)"
        BleOperationResult.Timeout -> "Timeout"
        BleOperationResult.NotInitiated -> "NotInitiated"
        BleOperationResult.Cancelled -> "Cancelled"
    }

    companion object {
        const val DEFAULT_OPERATION_TIMEOUT_MS = 15_000L

        /** Bound the wait for a missing MTU callback before Wi-Fi bootstrap begins. */
        const val DEFAULT_MTU_TIMEOUT_MS = 3_000L

        /** Discovery includes the iOS pairing gate, which may retry 3× with 3s delays. */
        const val DEFAULT_DISCOVERY_TIMEOUT_MS = 30_000L
    }
}
