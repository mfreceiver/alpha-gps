package com.sasch.cameragps.sharednew.bluetooth.session

import com.sasch.cameragps.sharednew.bluetooth.BleFailure
import com.sasch.cameragps.sharednew.bluetooth.SonyBluetoothConstants
import com.sasch.cameragps.sharednew.bluetooth.transport.BleOperation
import com.sasch.cameragps.sharednew.bluetooth.transport.BleOperationResult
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
 * One summary per handshake attempt: from the start of a discovery round to Ready / Error /
 * Cancelled (a disconnect, or the round being replaced by a newer one on the same handle).
 *
 * An attempt is owned by (identifier, connection generation, discovery sequence). A retry on
 * the same handle starts a new sequence and seals the previous owner first, so two devices or
 * two consecutive attempts never count each other's steps. Step results come from the
 * operation queue, which reports every operation it starts once with its final result.
 *
 * A step field holds the offset in milliseconds from the attempt's start at which the step
 * last completed, and that last result (`dd21=930ms/ok`); a retry only adds to `retries`. A
 * step the camera does not have is `missing`, one the attempt never reached is `notRun`, and
 * one still waiting for its answer when the attempt ended is `pending`. Offsets are
 * completion times: the difference between neighbouring steps includes the time the later
 * one spent queued behind other operations.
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

    private class Attempt(val generation: Long, val sequence: Int, val summary: AttemptSummary) {
        val steps = HandshakeStep.entries.associateWithTo(mutableMapOf()) { StepRecord() }

        /** Lower-cased UUIDs of the handshake characteristics the camera has; null until discovery succeeded. */
        var present: Set<String>? = null
        val retries: Int get() = steps.values.sumOf { (it.completions - 1).coerceAtLeast(0) }
    }

    private val attempts = mutableMapOf<String, Attempt>()
    private val generations = mutableMapOf<String, Long>()
    private val sequences = mutableMapOf<String, Int>()

    /** Starts a discovery round on [identifier]; an unfinished round of that device is sealed as cancelled. */
    fun begin(identifier: String, generation: Long) {
        val id = identifier.uppercase()
        seal(attempts.remove(id), BleHandshakeEnd.cancelled, null)
        val sequence = if (generations[id] == generation) (sequences[id] ?: 0) + 1 else 1
        generations[id] = generation
        sequences[id] = sequence
        attempts[id] = Attempt(generation, sequence, AttemptSummary.begin(KIND, nowMs, emit))
    }

    /** Discovery succeeded: remembers which handshake characteristics this camera has. */
    fun onServicesDiscovered(identifier: String, isPresent: (String) -> Boolean) {
        val attempt = attempts[identifier.uppercase()] ?: return
        attempt.present = HandshakeStep.entries.mapNotNull { it.characteristicUuid }
            .filter { isPresent(it) }
            .mapTo(mutableSetOf()) { it.lowercase() }
    }

    fun onOperationStarted(identifier: String, operation: BleOperation) {
        val step = stepOf(operation) ?: return
        attempts[identifier.uppercase()]?.steps?.getValue(step)?.started = true
    }

    /** Records the last completion of a handshake step; earlier completions of the same step only count as retries. */
    fun onOperationFinished(identifier: String, operation: BleOperation, result: BleOperationResult) {
        val step = stepOf(operation) ?: return
        val attempt = attempts[identifier.uppercase()] ?: return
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

    /** The device's connection ended (disconnect, clear) while a round was still unfinished. */
    fun retire(identifier: String) = finish(identifier, BleHandshakeEnd.cancelled)

    /** Seals every unfinished attempt and forgets the rounds counted so far. */
    fun clear() {
        attempts.keys.toList().forEach(::retire)
        generations.clear()
        sequences.clear()
    }

    /** Writes and seals the line of [attempt]. */
    private fun seal(attempt: Attempt?, end: BleHandshakeEnd, failure: BleFailure?) {
        if (attempt == null) return
        val summary = attempt.summary
        summary.put("gen", attempt.generation.toString())
        summary.put("seq", attempt.sequence.toString())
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
