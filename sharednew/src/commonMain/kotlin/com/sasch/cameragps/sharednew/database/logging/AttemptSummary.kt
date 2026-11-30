package com.sasch.cameragps.sharednew.database.logging

import kotlin.time.TimeSource

private val attemptClockOrigin = TimeSource.Monotonic.markNow()

/** Monotonic milliseconds on the process-wide attempt clock: the default clock of an [AttemptSummary]. */
internal fun attemptClockMs(): Long = attemptClockOrigin.elapsedNow().inWholeMilliseconds

/**
 * One local diagnostic line per attempt — a BLE handshake or a camera Wi-Fi preparation.
 * Like the existing probe diagnostics ([RemoteDiagnostics]) it keeps protocol metadata only
 * and measures offsets on a monotonic clock from the start of the attempt; unlike it, one
 * attempt is exactly one line in the ordinary log, numbered per kind across the process.
 * Nothing here is persisted or uploaded.
 *
 * [finish] seals the attempt: the first call emits the line and every later call is ignored,
 * so a normal result and the cleanup that follows it (a coroutine `finally`, a disconnect)
 * cannot emit twice. Fields written after the seal are dropped, and a sink that throws cannot
 * change the outcome of the attempt. Like the sessions it describes, a summary is only
 * touched from one dispatcher.
 *
 * Only enums, counts and monotonic offsets belong in a summary. Never pass a raw ByteArray,
 * an exception message, a device name or address, an SSID, password or BSSID, a coordinate,
 * a credential length or packet content, and never a result object's `toString`.
 */
internal class AttemptSummary private constructor(
    private val kind: String,
    /** Process-wide number of this attempt among the attempts of the same [kind]. */
    val number: Int,
    private val nowMs: () -> Long,
    private val emit: (String) -> Unit,
) {
    private val startedMs = nowMs()
    private val fields = LinkedHashMap<String, String>()
    private var sealed = false

    /** Milliseconds since this attempt started. */
    fun elapsedMs(): Long = nowMs() - startedMs

    /** Sets the field [name] to [value], in the order fields are first set; ignored once sealed. */
    fun put(name: String, value: String) {
        if (!sealed) fields[name] = value
    }

    /**
     * Seals the attempt and emits `"<kind> summary attempt=<number> end=<outcome> <fields…>",
     * at most once.
     *
     * The sink is a diagnostic like the summary itself: whatever it throws, a
     * [CancellationException] included, is swallowed here. A line that cannot be emitted
     * neither fails the attempt it describes nor passes the sink's exception off as a
     * cancellation of the caller.
     */
    fun finish(outcome: Enum<*>) {
        if (sealed) return
        sealed = true
        val line = StringBuilder("$kind summary attempt=$number end=${outcome.name}")
        for ((name, value) in fields) line.append(' ').append(name).append('=').append(value)
        try {
            emit(line.toString())
        } catch (_: Exception) {
            // Diagnostics only: a failing sink must never change the outcome of the attempt it describes.
        }
    }

    companion object {
        /** Attempt counters per kind, process-wide; only touched from the session dispatcher. */
        private val counters = mutableMapOf<String, Int>()

        fun begin(kind: String, nowMs: () -> Long = ::attemptClockMs, emit: (String) -> Unit): AttemptSummary {
            val number = (counters[kind] ?: 0) + 1
            counters[kind] = number
            return AttemptSummary(kind, number, nowMs, emit)
        }
    }
}
