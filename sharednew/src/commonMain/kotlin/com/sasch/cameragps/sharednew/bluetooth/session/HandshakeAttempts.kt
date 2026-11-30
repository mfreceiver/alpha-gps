package com.sasch.cameragps.sharednew.bluetooth.session

import com.sasch.cameragps.sharednew.bluetooth.BleFailure
import com.sasch.cameragps.sharednew.bluetooth.SonyBluetoothConstants
import com.sasch.cameragps.sharednew.bluetooth.transport.BleOperation
import com.sasch.cameragps.sharednew.bluetooth.transport.BleOperationResult
import com.sasch.cameragps.sharednew.bluetooth.transport.BleOperationToken
import com.sasch.cameragps.sharednew.bluetooth.transport.summaryLabel
import com.sasch.cameragps.sharednew.database.logging.AttemptSummary
import com.sasch.cameragps.sharednew.database.logging.attemptClockMs

/** How a handshake attempt ended. */
internal enum class BleHandshakeEnd { ready, error, cancelled }

/** What the CC0D capability read established, independent of the bytes it returned. */
internal enum class HandshakeCapability { missing, readFailure, malformed, supported, unsupported, timeout }

/** The steps whose completion a handshake summary records, in the order the handshake runs them. */
internal enum class HandshakeStep(val field: String, val characteristicUuid: String?) {
    DISCOVERY("discovery", null),
    DD01("dd01", SonyBluetoothConstants.CHARACTERISTIC_LOCATION_ENABLED_IN_CAMERA),
    DD21("dd21", SonyBluetoothConstants.CHARACTERISTIC_READ_UUID),
    DD30("dd30", SonyBluetoothConstants.CHARACTERISTIC_ENABLE_UNLOCK_GPS_COMMAND),
    DD31("dd31", SonyBluetoothConstants.CHARACTERISTIC_ENABLE_LOCK_GPS_COMMAND),
    CC0D("cc0d", SonyBluetoothConstants.CAMERA_SUPPORT_UUID),
    CC0E("cc0e", SonyBluetoothConstants.INITIAL_SETTING_RESULT_UUID),
    CC13("cc13", SonyBluetoothConstants.TIME_SYNC_CHARACTERISTIC_UUID),
}

/**
 * One discovery round of a device, as [HandshakeAttempts.begin] hands it to the coroutine that
 * runs the round. It is an identity and nothing else: the coroutine keeps the round it started
 * and asks [HandshakeAttempts.isCurrent] before it writes an outcome, so a round that was
 * replaced meanwhile (a later connection event on the same handle) cannot end the round that
 * replaced it. The generation and sequence are the ones its summary line reports.
 */
internal class HandshakeRound(val generation: Long, val sequence: Int)

/**
 * One summary per handshake attempt: from the start of a discovery round to Ready / Error /
 * Cancelled (a disconnect, or the round being replaced by a newer one on the same handle).
 *
 * An attempt is owned by (identifier, connection generation, discovery sequence). A retry on
 * the same handle starts a new sequence and seals the previous owner first, so two devices or
 * two consecutive attempts never count each other's steps.
 *
 * Step results come from the operation queue, which reports every operation it hands to the
 * transport with a [BleOperationToken] and that operation's outcome under the same token. The
 * round that is current when an operation starts owns it, whatever the queue later says about
 * it: the timeout of a step a replaced round left waiting is neither a retry nor a result of
 * the round that replaced it, because sealing a round forgets its operations.
 *
 * Discovery is the one exception: it is bound to its round already when it is enqueued, not
 * when it starts. Two later connection events can queue two discoveries behind the first one;
 * by the time the lane reaches them, both rounds that queued them may have been replaced. A
 * discovery whose round is no longer current is dropped before it reaches the transport (the
 * queue's `shouldExecute` gate sees the round the enqueue attached), so it neither appears as
 * the newer round's discovery nor adds a retry to it.
 *
 * A step field holds the offset in milliseconds from the attempt's start at which the step
 * last completed, and that last result (`dd21=930ms/ok`); a retry only adds to `retries`. A
 * step the camera does not have is `missing`, one the attempt never reached is `notRun`, and
 * one still waiting for its answer when the attempt ended is `pending`. An answer the queue
 * accepted counts at once, so a link that drops right behind it leaves the step answered.
 * Offsets are completion times: the difference between neighbouring steps includes the time
 * the later one spent queued behind other operations.
 */
internal class HandshakeAttempts(
    private val nowMs: () -> Long = ::attemptClockMs,
    private val emit: (String) -> Unit,
) {
    private class StepRecord {
        var started = false
        var completions = 0
        var offsetMs = 0L
        var result = ""
    }

    private class Attempt(val round: HandshakeRound, val summary: AttemptSummary) {
        val steps = HandshakeStep.entries.associateWithTo(mutableMapOf()) { StepRecord() }

        /** Lower-cased UUIDs of the handshake characteristics the camera has; null until discovery succeeded. */
        var present: Set<String>? = null
        val retries: Int get() = steps.values.sumOf { (it.completions - 1).coerceAtLeast(0) }

        /** Tokens of the operations this round started and has not been told the outcome of. */
        val waiting = mutableSetOf<BleOperationToken>()
    }

    private val attempts = mutableMapOf<String, Attempt>()

    /** The round that started an operation, by the token the queue issued for it. */
    private val owners = mutableMapOf<BleOperationToken, Attempt>()
    private val generations = mutableMapOf<String, Long>()
    private val sequences = mutableMapOf<String, Int>()

    /**
     * Starts a discovery round on [identifier]; an unfinished round of that device is sealed as
     * cancelled. Returns the new round, to be shown to [isCurrent] before its outcome is written.
     */
    fun begin(identifier: String, generation: Long): HandshakeRound {
        val id = identifier.uppercase()
        seal(attempts.remove(id), BleHandshakeEnd.cancelled, null)
        val sequence = if (generations[id] == generation) (sequences[id] ?: 0) + 1 else 1
        generations[id] = generation
        sequences[id] = sequence
        val round = HandshakeRound(generation, sequence)
        attempts[id] = Attempt(round, AttemptSummary.begin(KIND, nowMs, emit))
        return round
    }

    /**
     * Whether [round] is still the open round of [identifier]. Once the round was sealed —
     * replaced by a newer round, ended, retired or cleared — it is not, and no outcome may be
     * written for it anymore: the device's session and summary then belong to another round.
     */
    fun isCurrent(identifier: String, round: HandshakeRound): Boolean =
        attempts[identifier.uppercase()]?.round === round

    /** Discovery succeeded: remembers which handshake characteristics this camera has. */
    fun onServicesDiscovered(identifier: String, isPresent: (String) -> Boolean) {
        val attempt = attempts[identifier.uppercase()] ?: return
        attempt.present = HandshakeStep.entries.mapNotNull { it.characteristicUuid }
            .filter { isPresent(it) }
            .mapTo(mutableSetOf()) { it.lowercase() }
    }

    /** The device's current round handed [operation] to the transport: the round keeps its [token]. */
    fun onOperationStarted(identifier: String, operation: BleOperation, token: BleOperationToken) {
        val step = stepOf(operation) ?: return
        val attempt = attempts[identifier.uppercase()] ?: return
        attempt.steps.getValue(step).started = true
        owners[token] = attempt
        attempt.waiting += token
    }

    /**
     * Records the outcome of the operation [token] was issued for on the round that started it,
     * if that round is still open; earlier completions of the same step only count as retries.
     */
    fun onOperationFinished(operation: BleOperation, result: BleOperationResult, token: BleOperationToken) {
        val step = stepOf(operation) ?: return
        val attempt = owners.remove(token) ?: return
        attempt.waiting -= token
        val record = attempt.steps.getValue(step)
        record.started = true
        record.completions++
        record.offsetMs = attempt.summary.elapsedMs()
        record.result = if (step == HandshakeStep.CC0D) capabilityOf(result) else result.summaryLabel()
    }

    /** Ends the device's attempt, if it is still unfinished, and forgets it. */
    fun finish(identifier: String, end: BleHandshakeEnd, failure: BleFailure? = null) {
        seal(attempts.remove(identifier.uppercase()), end, failure)
    }

    /** The device's connection ended (disconnect, clear): the unfinished round and its round counters go. */
    fun retire(identifier: String) {
        val id = identifier.uppercase()
        finish(id, BleHandshakeEnd.cancelled)
        generations.remove(id)
        sequences.remove(id)
    }

    /** Seals every unfinished attempt and forgets the rounds counted so far. */
    fun clear() {
        attempts.keys.toList().forEach(::retire)
        generations.clear()
        sequences.clear()
    }

    /** Writes and seals the line of [attempt]. */
    private fun seal(attempt: Attempt?, end: BleHandshakeEnd, failure: BleFailure?) {
        if (attempt == null) return
        // Whatever the queue still owes this round is no longer anybody's result.
        attempt.waiting.forEach(owners::remove)
        attempt.waiting.clear()
        val summary = attempt.summary
        summary.put("gen", attempt.round.generation.toString())
        summary.put("seq", attempt.round.sequence.toString())
        for (step in HandshakeStep.entries) summary.put(step.field, describe(step, attempt))
        summary.put("retries", attempt.retries.toString())
        summary.put("total", "${summary.elapsedMs()}ms")
        if (failure != null) {
            summary.put("reason", failure.reason.name)
            summary.put("stage", failure.stage.name)
        }
        summary.finish(end)
    }

    private fun describe(step: HandshakeStep, attempt: Attempt): String {
        val record = attempt.steps.getValue(step)
        if (record.completions > 0) return "${record.offsetMs}ms/${record.result}"
        if (record.started) return "pending"
        // Without a successful discovery there is nothing to be missing from.
        val uuid = step.characteristicUuid ?: return "notRun"
        val present = attempt.present ?: return "notRun"
        return if (uuid.lowercase() in present) "notRun" else "missing"
    }

    private fun capabilityOf(result: BleOperationResult): String = when (result) {
        is BleOperationResult.Success -> when (result.value?.let(::parseTimeAreaSupport)) {
            true -> HandshakeCapability.supported.name
            false -> HandshakeCapability.unsupported.name
            null -> HandshakeCapability.malformed.name
        }

        BleOperationResult.Timeout -> HandshakeCapability.timeout.name
        else -> HandshakeCapability.readFailure.name
    }

    private fun stepOf(operation: BleOperation): HandshakeStep? = when (operation) {
        BleOperation.DiscoverServices -> HandshakeStep.DISCOVERY
        is BleOperation.RequestMtu -> null
        is BleOperation.Subscribe -> byUuid[operation.characteristicUuid.lowercase()]
            ?.takeIf { (it == HandshakeStep.DD01 || it == HandshakeStep.CC0E) && operation.enable }

        is BleOperation.Read -> byUuid[operation.characteristicUuid.lowercase()]
            ?.takeIf { it == HandshakeStep.DD21 || it == HandshakeStep.CC0D }

        is BleOperation.Write -> when {
            operation.characteristicUuid.equals(SonyBluetoothConstants.TIME_SYNC_CHARACTERISTIC_UUID, true) ->
                HandshakeStep.CC13

            // DD30 also carries the location-lock release, which is not a handshake step.
            (operation.characteristicUuid.equals(SonyBluetoothConstants.CHARACTERISTIC_ENABLE_UNLOCK_GPS_COMMAND, true) ||
                operation.characteristicUuid.equals(SonyBluetoothConstants.CHARACTERISTIC_ENABLE_LOCK_GPS_COMMAND, true)) &&
                operation.value.contentEquals(SonyBluetoothConstants.GPS_ENABLE_COMMAND) ->
                byUuid[operation.characteristicUuid.lowercase()]

            else -> null
        }
    }

    private companion object {
        const val KIND = "Handshake"
        val byUuid = HandshakeStep.entries.mapNotNull { step ->
            step.characteristicUuid?.let { it.lowercase() to step }
        }.toMap()
    }
}
